/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "jni_env_ext.h"

#include <algorithm>
#include <vector>

#include "android-base/stringprintf.h"

#include "app_failure.h"
#include "app_stop.h"
#include "base/mutex.h"
#include "base/to_str.h"
#include "check_jni.h"
#include "indirect_reference_table.h"
#include "gc/heap.h"
#include "gc_root-inl.h"
#include "java_vm_ext.h"
#include "jni_internal.h"
#include "lock_word.h"
#include "mirror/object-inl.h"
#include "nth_caller_visitor.h"
#include "scoped_thread_state_change.h"
#include "thread-current-inl.h"
#include "thread_list.h"

namespace art {

using android::base::StringPrintf;

static constexpr size_t kMonitorsInitial = 32;  // Arbitrary.
static constexpr size_t kMonitorsMax = 4096;  // Arbitrary sanity check.

const JNINativeInterface* JNIEnvExt::table_override_ = nullptr;

bool JNIEnvExt::CheckLocalsValid(JNIEnvExt* in) NO_THREAD_SAFETY_ANALYSIS {
  if (in == nullptr) {
    return false;
  }
  return in->locals_.IsValid();
}

jint JNIEnvExt::GetEnvHandler(JavaVMExt* vm, /*out*/void** env, jint version) {
  UNUSED(vm);
  // GetEnv always returns a JNIEnv* for the most current supported JNI version,
  // and unlike other calls that take a JNI version doesn't care if you supply
  // JNI_VERSION_1_1, which we don't otherwise support.
  if (JavaVMExt::IsBadJniVersion(version) && version != JNI_VERSION_1_1) {
    return JNI_EVERSION;
  }
  Thread* thread = Thread::Current();
  CHECK(thread != nullptr);
  *env = thread->GetJniEnv();
  return JNI_OK;
}

JNIEnvExt* JNIEnvExt::Create(Thread* self_in, JavaVMExt* vm_in, std::string* error_msg) {
  std::unique_ptr<JNIEnvExt> ret(new JNIEnvExt(self_in, vm_in, error_msg));
  if (CheckLocalsValid(ret.get())) {
    return ret.release();
  }
  return nullptr;
}

JNIEnvExt::JNIEnvExt(Thread* self_in, JavaVMExt* vm_in, std::string* error_msg)
    : self_(self_in),
      vm_(vm_in),
      local_ref_cookie_(kIRTFirstSegment),
      locals_(kLocalsInitial, kLocal, IndirectReferenceTable::ResizableCapacity::kYes, error_msg),
      monitors_("monitors", kMonitorsInitial, kMonitorsMax),
      critical_use_reported_(false),
      disabled_moves_(0),
      check_jni_(false),
      runtime_deleted_(false) {
  MutexLock mu(Thread::Current(), *Locks::jni_function_table_lock_);
  check_jni_ = vm_in->IsCheckJniEnabled();
  functions = GetFunctionTable(check_jni_);
  unchecked_functions_ = GetJniNativeInterface();
}

void JNIEnvExt::SetFunctionsToRuntimeShutdownFunctions() {
  functions = GetRuntimeShutdownNativeInterface();
  runtime_deleted_ = true;
}

JNIEnvExt::~JNIEnvExt() {
}

jobject JNIEnvExt::NewLocalRef(mirror::Object* obj) {
  if (obj == nullptr) {
    return nullptr;
  }
  std::string error_msg;
  jobject ref = reinterpret_cast<jobject>(locals_.Add(local_ref_cookie_, obj, &error_msg));
  if (UNLIKELY(ref == nullptr)) {
    // This is really unexpected if we allow resizing local IRTs...
    LOG(FATAL) << error_msg;
    UNREACHABLE();
  }
  return ref;
}

void JNIEnvExt::DeleteLocalRef(jobject obj) {
  if (obj != nullptr) {
    locals_.Remove(local_ref_cookie_, reinterpret_cast<IndirectRef>(obj));
  }
}

void JNIEnvExt::SetCheckJniEnabled(bool enabled) {
  check_jni_ = enabled;
  MutexLock mu(Thread::Current(), *Locks::jni_function_table_lock_);
  functions = GetFunctionTable(enabled);
  // Check whether this is a no-op because of override.
  if (enabled && JNIEnvExt::table_override_ != nullptr) {
    LOG(WARNING) << "Enabling CheckJNI after a JNIEnv function table override is not functional.";
  }
}

void JNIEnvExt::DumpReferenceTables(std::ostream& os) {
  locals_.Dump(os);
  monitors_.Dump(os);
}

// The innermost native method's stack frame, as the call from Java left it; 0 in pure native code.
static uintptr_t GetNativeFrame(Thread* self) {
  const ManagedStack* stack = self->GetManagedStack();
  ArtMethod** quick_frame = stack->GetTopQuickFrame();
  return quick_frame != nullptr ? reinterpret_cast<uintptr_t>(quick_frame)
                                : reinterpret_cast<uintptr_t>(stack->GetTopShadowFrame());
}

void JNIEnvExt::PushFrame(int capacity) {
  DCHECK_GE(locals_.FreeCapacity(), static_cast<size_t>(capacity));
  stacked_local_ref_cookies_.emplace_back(GetNativeFrame(self_), local_ref_cookie_);
  local_ref_cookie_ = locals_.GetSegmentState();
}

bool JNIEnvExt::HasFrame() {
  const uintptr_t current_frame = GetNativeFrame(self_);
  auto its = std::find_if(stacked_local_ref_cookies_.rbegin(), stacked_local_ref_cookies_.rend(),
                          [=](const auto& frame) { return frame.first == current_frame; });
  if (its == stacked_local_ref_cookies_.rend()) {
    return false;
  }
  stacked_local_ref_cookies_.erase(its.base(), stacked_local_ref_cookies_.end());
  return true;
}

void JNIEnvExt::PopFrame() {
  locals_.SetSegmentState(local_ref_cookie_);
  local_ref_cookie_ = stacked_local_ref_cookies_.back().second;
  stacked_local_ref_cookies_.pop_back();
}

// Note: the offset code is brittle, as we can't use OFFSETOF_MEMBER or offsetof easily. Thus, there
//       are tests in jni_internal_test to match the results against the actual values.

// This is encoding the knowledge of the structure and layout of JNIEnv fields.
static size_t JNIEnvSize(size_t pointer_size) {
  // A single pointer.
  return pointer_size;
}

Offset JNIEnvExt::SegmentStateOffset(size_t pointer_size) {
  size_t locals_offset = JNIEnvSize(pointer_size) +
                         2 * pointer_size +          // Thread* self + JavaVMExt* vm.
                         4 +                         // local_ref_cookie.
                         (pointer_size - 4);         // Padding.
  size_t irt_segment_state_offset =
      IndirectReferenceTable::SegmentStateOffset(pointer_size).Int32Value();
  return Offset(locals_offset + irt_segment_state_offset);
}

Offset JNIEnvExt::LocalRefCookieOffset(size_t pointer_size) {
  return Offset(JNIEnvSize(pointer_size) +
                2 * pointer_size);          // Thread* self + JavaVMExt* vm
}

Offset JNIEnvExt::SelfOffset(size_t pointer_size) {
  return Offset(JNIEnvSize(pointer_size));
}

// Use some defining part of the caller's frame as the identifying mark for the JNI segment.
static uintptr_t GetJavaCallFrame(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_) {
  NthCallerVisitor zeroth_caller(self, 0, false);
  zeroth_caller.WalkStack();
  if (zeroth_caller.caller == nullptr) {
    // No Java code, must be from pure native code.
    return 0;
  } else if (zeroth_caller.GetCurrentQuickFrame() == nullptr) {
    // Shadow frame = interpreter. Use the actual shadow frame's address.
    DCHECK(zeroth_caller.GetCurrentShadowFrame() != nullptr);
    return reinterpret_cast<uintptr_t>(zeroth_caller.GetCurrentShadowFrame());
  } else {
    // Quick frame = compiled code. Use the bottom of the frame.
    return reinterpret_cast<uintptr_t>(zeroth_caller.GetCurrentQuickFrame());
  }
}

void JNIEnvExt::RecordMonitorEnter(jobject obj) {
  locked_objects_.emplace_back(GetJavaCallFrame(self_), self_->DecodeJObject(obj));
}

static std::string ComputeMonitorDescription(Thread* self, ObjPtr<mirror::Object> o)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  if ((o->GetLockWord(false).GetState() == LockWord::kThinLocked) &&
      Locks::mutator_lock_->IsExclusiveHeld(self)) {
    // Getting the identity hashcode here would result in lock inflation and suspension of the
    // current thread, which isn't safe if this is the only runnable thread.
    return StringPrintf("<@addr=0x%" PRIxPTR "> (a %s)",
                        reinterpret_cast<intptr_t>(o.Ptr()),
                        o->PrettyTypeOf().c_str());
  } else {
    // IdentityHashCode can cause thread suspension, which would invalidate o if it moved. So
    // we get the pretty type before we call IdentityHashCode.
    const std::string pretty_type(o->PrettyTypeOf());
    return StringPrintf("<0x%08x> (a %s)", o->IdentityHashCode(), pretty_type.c_str());
  }
}

bool JNIEnvExt::CheckMonitorRelease(jobject obj) {
  uintptr_t current_frame = GetJavaCallFrame(self_);
  ObjPtr<mirror::Object> object = self_->DecodeJObject(obj);
  bool elsewhere = false;
  for (auto it = locked_objects_.rbegin(); it != locked_objects_.rend(); ++it) {
    if (it->second.Read() == object) {
      if (it->first == current_frame) {
        locked_objects_.erase(std::next(it).base());
        return true;
      }
      elsewhere = true;
    }
  }
  if (elsewhere) {
    // It was locked in another JNI "session."
    std::string monitor_descr = ComputeMonitorDescription(self_, object);
    vm_->JniAbortF("<JNI MonitorExit>",
                  "Unlocking monitor that wasn't locked here: %s",
                  monitor_descr.c_str());
    return false;
  }
  return true;
}

void JNIEnvExt::BeginCritical() {
  if (critical_frames_.empty()) {
    critical_start_us_ = self_->GetCpuMicroTime();
  }
  critical_frames_.push_back(GetJavaCallFrame(self_));
}

void JNIEnvExt::EndCritical() {
  critical_frames_.pop_back();
  if (critical_frames_.empty()) {
    critical_use_reported_ = false;
  }
}

void JNIEnvExt::MonitorExitRefused() {
  if (!app_failure::Survives(self_) || self_->GetEmbedderTag() != nullptr ||
      monitors_.Size() == 0) {
    return;
  }
  if (check_jni_ && GetJavaCallFrame(self_) != 0) {
    return;  // CheckNoHeldMonitors
  }
  std::string name;
  self_->GetThreadName(name);
  LOG(FATAL) << "JNI ERROR: thread " << name << " of no app can't exit a monitor that it entered";
}

void JNIEnvExt::CheckNoHeldMonitors() {
  // The locked_objects_ are grouped by their stack frame component, as this enforces structured
  // locking, and the groups form a stack. So the current frame entries are at the end. Check
  // whether the vector is empty, and when there are elements, whether the last element belongs
  // to this call - this signals that there are unlocked monitors.
  if (!locked_objects_.empty()) {
    uintptr_t current_frame = GetJavaCallFrame(self_);
    if (locked_objects_.back().first == current_frame) {
      std::string monitor_descr =
          ComputeMonitorDescription(self_, locked_objects_.back().second.Read());
      vm_->JniAbortF("<JNI End>",
                    "Still holding a locked object on JNI end: %s",
                    monitor_descr.c_str());
      ExitMonitors(current_frame);
      app_stop::FrameMonitorsReleased(self_, /*frame_ends=*/ true);
    } else if (kIsDebugBuild) {
      // Make sure there are really no other entries and our checking worked as expected.
      for (const auto& check_pair : locked_objects_) {
        CHECK_NE(check_pair.first, current_frame);
      }
    }
  }
  // Ensure critical locks aren't held when returning to Java.
  if (!critical_frames_.empty() && critical_frames_.back() == GetJavaCallFrame(self_)) {
    vm_->JniAbortF("<JNI End>",
                  "Critical lock held when returning to Java on thread %s",
                  ToStr<Thread>(*self_).c_str());
    const uintptr_t current_frame = critical_frames_.back();
    while (!critical_frames_.empty() && critical_frames_.back() == current_frame) {
      EndCritical();
    }
  }
  // A native method further out may still have a pointer.
  if (critical_frames_.empty()) {
    EnableAllMoves();
  }
}

void JNIEnvExt::ExitMonitors(uintptr_t frame) NO_THREAD_SAFETY_ANALYSIS {
  while (!locked_objects_.empty() && locked_objects_.back().first == frame) {
    ObjPtr<mirror::Object> object = locked_objects_.back().second.Read();
    locked_objects_.pop_back();
    monitors_.Remove(object);
    if (self_->HoldsLock(object)) {
      object->MonitorExit(self_);
    }
  }
}

void JNIEnvExt::VisitLockedObjectRoots(RootVisitor* visitor, const RootInfo& root_info) {
  for (auto& pair : locked_objects_) {
    pair.second.VisitRoot(visitor, root_info);
  }
}

void JNIEnvExt::DisableMoves() {
  ++disabled_moves_;
  gc::Heap* heap = Runtime::Current()->GetHeap();
  if (!kUseReadBarrier) {
    heap->IncrementDisableMovingGC(self_);
  } else {
    // For the CC collector, we only need to wait for the thread flip rather than the whole GC
    // to occur thanks to the to-space invariant.
    heap->IncrementDisableThreadFlip(self_);
  }
}

void JNIEnvExt::EnableMoves() {
  if (disabled_moves_ == 0) {
    return;
  }
  --disabled_moves_;
  gc::Heap* heap = Runtime::Current()->GetHeap();
  if (!kUseReadBarrier) {
    heap->DecrementDisableMovingGC(self_);
  } else {
    heap->DecrementDisableThreadFlip(self_);
  }
}

void JNIEnvExt::EnableAllMoves() {
  while (disabled_moves_ != 0) {
    EnableMoves();
  }
}

static void ThreadResetFunctionTable(Thread* thread, void* arg ATTRIBUTE_UNUSED)
    REQUIRES(Locks::jni_function_table_lock_) {
  JNIEnvExt* env = thread->GetJniEnv();
  bool check_jni = env->IsCheckJniEnabled();
  env->functions = JNIEnvExt::GetFunctionTable(check_jni);
}

void JNIEnvExt::SetTableOverride(const JNINativeInterface* table_override) {
  MutexLock mu(Thread::Current(), *Locks::thread_list_lock_);
  MutexLock mu2(Thread::Current(), *Locks::jni_function_table_lock_);

  JNIEnvExt::table_override_ = table_override;

  // See if we have a runtime. Note: we cannot run other code (like JavaVMExt's CheckJNI install
  // code), as we'd have to recursively lock the mutex.
  Runtime* runtime = Runtime::Current();
  if (runtime != nullptr) {
    runtime->GetThreadList()->ForEach(ThreadResetFunctionTable, nullptr);
  }
}

const JNINativeInterface* JNIEnvExt::GetFunctionTable(bool check_jni) {
  const JNINativeInterface* override = JNIEnvExt::table_override_;
  if (override != nullptr) {
    return override;
  }
  return check_jni ? GetCheckJniNativeInterface() : GetJniNativeInterface();
}

}  // namespace art
