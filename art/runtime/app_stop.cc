/* SPDX-License-Identifier: MIT */
#include "app_stop.h"

#include <pthread.h>
#include <unistd.h>

#include <algorithm>
#include <list>
#include <memory>
#include <unordered_map>

#include "app_info.h"
#include "art_method-inl.h"
#include "base/mutex-inl.h"
#include "base/time_utils.h"
#include "arch/context.h"
#include "android-base/strings.h"
#include "class_linker.h"
#include "gc/heap.h"
#include "handle_scope-inl.h"
#include "intern_table.h"
#include "interpreter/shadow_frame-inl.h"
#include "jni/java_vm_ext.h"
#include "jni/jni_internal.h"
#include "mirror/class-inl.h"
#include "mirror/class_loader.h"
#include "mirror/object-inl.h"
#include "mirror/object-refvisitor-inl.h"
#include "mirror/object_array-inl.h"
#include "monitor.h"
#include "runtime.h"
#include "scoped_thread_state_change-inl.h"
#include "stack.h"
#include "thread-inl.h"
#include "thread_list.h"
#include "verifier/method_verifier.h"
#include "well_known_classes.h"

namespace art {
namespace app_stop {

namespace {

// How far a static field of a shared class may be from an object that counts as shared. A present
// limit, for the time of the search: objects further away are missed.
constexpr uint8_t kMaxReferences = 4;
constexpr size_t kReferencesBetweenSuspendChecks = 1000;
// Where a search ends undecided.
constexpr size_t kMaxSearchedReferences = 200'000;
// How long art_stop_app and a kick wait for a thread to reach a suspend point.
constexpr uint64_t kStopSuspendNs = MsToNs(100);
constexpr uint64_t kKickSuspendNs = MsToNs(2);

constexpr uint64_t kKickNs = MsToNs(100);
// From here on monitors of shared objects hold no thread back.
constexpr uint64_t kDeadlineNs = MsToNs(5000);
// From here on a thread that is still there is reported, and kicks are rare.
constexpr uint64_t kLeftOverNs = kDeadlineNs + MsToNs(2000);
constexpr uint64_t kLateKickNs = MsToNs(1000);
// How long shared code gets ordinary interruptions before they are ThreadDeath.
constexpr uint64_t kInterruptionsNs = MsToNs(1000);

ObjPtr<mirror::ClassLoader> SystemLoader(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_) {
  return ObjPtr<mirror::ClassLoader>::DownCast(
      self->DecodeJObject(Runtime::Current()->GetSystemClassLoader()));
}

// Finds which of some objects are shared: a value within kMaxReferences references of a static
// field of a shared class, a Class of a shared loader, or a string constant. Lets itself be
// suspended, allocates nothing on the heap and waits for no other thread, since the threads that
// hold the objects are suspended meanwhile. The caller keeps the GC from moving objects.
// After kMaxSearchedReferences it ends, and every object it hasn't found counts as shared: a block
// on it holds the thread until the block's end or the deadline.
class SharedObjectSearch {
 public:
  explicit SharedObjectSearch(Thread* self)
      : self_(self), handles_(self), path_handles_(self) {}

  // Returns the target's index.
  size_t Add(ObjPtr<mirror::Object> object) REQUIRES_SHARED(Locks::mutator_lock_) {
    for (size_t i = 0; i < targets_.size(); i++) {
      if (targets_[i].Get() == object) {
        return i;
      }
    }
    targets_.push_back(handles_.NewHandle(object));
    shared_.push_back(false);
    return targets_.size() - 1;
  }

  mirror::Object* Get(size_t target) REQUIRES_SHARED(Locks::mutator_lock_) {
    return targets_[target].Get();
  }

  bool IsShared(size_t target) const { return shared_[target]; }
  bool MayBeShared(size_t target) const { return shared_[target] || cut_short_; }

  // Not while threads are suspended.
  void LogIfCutShort() const {
    if (cut_short_) {
      LOG(WARNING) << "stop: the search for shared objects ended after " << references_
                   << " references; " << targets_.size() - found_
                   << " locked objects count as shared undecided";
    }
  }

  void Run() REQUIRES_SHARED(Locks::mutator_lock_) {
    for (size_t i = 0; i < targets_.size(); i++) {
      mirror::Object* target = targets_[i].Get();
      if (target->IsClass() ? IsSharedClass(target->AsClass()) :
          target->IsString() && Runtime::Current()->GetInternTable()->LookupStrong(
              self_, target->AsString()) == target) {
        Found(i);
      }
    }
    if (found_ == targets_.size()) {
      return;
    }
    for (uint8_t i = 0; i < kMaxReferences; i++) {
      path_.push_back(path_handles_.NewHandle<mirror::Object>(nullptr));
    }
    VariableSizedHandleScope class_handles(self_);
    std::vector<Handle<mirror::Class>> classes;
    {
      class Collect : public ClassVisitor {
       public:
        Collect(VariableSizedHandleScope* handles, std::vector<Handle<mirror::Class>>* classes)
            : handles_(handles), classes_(classes) {}
        bool operator()(ObjPtr<mirror::Class> klass) override REQUIRES_SHARED(Locks::mutator_lock_) {
          if (klass->IsResolved() && klass->NumReferenceStaticFields() != 0 && IsSharedClass(klass)) {
            classes_->push_back(handles_->NewHandle(klass));
          }
          return true;
        }

       private:
        VariableSizedHandleScope* const handles_;
        std::vector<Handle<mirror::Class>>* const classes_;
      } collect(&class_handles, &classes);
      Runtime::Current()->GetClassLinker()->VisitClasses(&collect);
    }
    const PointerSize pointer_size = Runtime::Current()->GetClassLinker()->GetImagePointerSize();
    for (Handle<mirror::Class> klass : classes) {
      MemberOffset offset = klass->GetFirstReferenceStaticFieldOffset(pointer_size);
      for (uint32_t i = 0; i < klass->NumReferenceStaticFields(); i++) {
        Visit(klass->GetFieldObject<mirror::Object>(offset), kMaxReferences - 1);
        if (IsDone()) {
          return;
        }
        offset = MemberOffset(offset.Uint32Value() + sizeof(mirror::HeapReference<mirror::Object>));
      }
    }
  }

  size_t references() const { return references_; }

 private:
  // The references of an object but those of weak kinds, of a Class to its statics, and of the VM.
  class Fields {
   public:
    Fields(SharedObjectSearch* search, uint8_t remaining)
        : search_(search), remaining_(remaining) {}
    void operator()(ObjPtr<mirror::Object> object, MemberOffset offset, bool is_static) const
        REQUIRES_SHARED(Locks::mutator_lock_) {
      if (!is_static && offset.Uint32Value() != mirror::Object::ClassOffset().Uint32Value()) {
        search_->Visit(object->GetFieldObject<mirror::Object>(offset), remaining_);
      }
    }
    void operator()(ObjPtr<mirror::Class>, ObjPtr<mirror::Reference>) const {}
    void VisitRootIfNonNull(mirror::CompressedReference<mirror::Object>*) const {}
    void VisitRoot(mirror::CompressedReference<mirror::Object>*) const {}

   private:
    SharedObjectSearch* const search_;
    const uint8_t remaining_;
  };

  bool IsDone() const { return found_ == targets_.size() || cut_short_; }

  void Found(size_t target) {
    if (!shared_[target]) {
      shared_[target] = true;
      found_++;
    }
  }

  // remaining: how many references may still be followed from object.
  void Visit(mirror::Object* object, uint8_t remaining) REQUIRES_SHARED(Locks::mutator_lock_) {
    if (IsDone()) {
      return;
    }
    if (++references_ == kMaxSearchedReferences) {
      cut_short_ = true;
      return;
    }
    path_[remaining].Assign(object);
    if (references_ % kReferencesBetweenSuspendChecks == 0 &&
        (self_->ReadFlag(kSuspendRequest) || self_->ReadFlag(kCheckpointRequest))) {
      self_->CheckSuspend();
      // a seen object may have been freed and its address taken by another
      seen_.clear();
    }
    if (object == nullptr) {
      return;
    }
    for (size_t i = 0; i < targets_.size(); i++) {
      if (targets_[i].Get() == object) {
        Found(i);
      }
    }
    if (remaining == 0) {
      return;
    }
    uint8_t& seen_with = seen_[object];
    if (seen_with >= remaining) {
      return;
    }
    seen_with = remaining;
    if (object->IsObjectArray()) {  // VisitReferences would read the rest of it after the end
      ObjPtr<mirror::ObjectArray<mirror::Object>> array = object->AsObjectArray<mirror::Object>();
      for (int32_t i = 0; i < array->GetLength() && !IsDone(); i++) {
        Visit(array->GetWithoutChecks(i).Ptr(), remaining - 1);
      }
      return;
    }
    Fields fields(this, remaining - 1);
    object->VisitReferences</*kVisitNativeRoots=*/ false>(fields, fields);
  }

  Thread* const self_;
  VariableSizedHandleScope handles_, path_handles_;
  std::vector<Handle<mirror::Object>> targets_;
  std::vector<bool> shared_;
  size_t found_ = 0;
  std::vector<MutableHandle<mirror::Object>> path_;
  std::unordered_map<mirror::Object*, uint8_t> seen_;
  size_t references_ = 0;
  bool cut_short_ = false;
};

void CollectFrameMonitors(Thread* thread, ShadowFrame* frame,
                          std::vector<mirror::Object*>* monitors)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  ArtMethod* method = frame->GetMethod();
  if (method->IsNative() || method->IsProxyMethod() || method->GetCodeItem() == nullptr) {
    return;
  }
  if (method->MustCountLocks()) {
    frame->GetLockCountData().VisitMonitors([&](mirror::Object** object) {
      monitors->push_back(*object);
    });
    return;
  }
  std::vector<verifier::MethodVerifier::DexLockInfo> locks;
  verifier::MethodVerifier::FindLocksAtDexPc(
      method, frame->GetDexPC(), &locks,
      app_info::TargetSdkVersionFor(method->GetDeclaringClass(), thread));
  for (const verifier::MethodVerifier::DexLockInfo& lock : locks) {
    if (lock.dex_registers.empty()) {
      LOG(ERROR) << "stop: a monitor without a register in " << method->PrettyMethod();
    } else {
      monitors->push_back(frame->GetVRegReference(*lock.dex_registers.begin()));
    }
  }
}

// The objects whose monitors the app frames of a thread hold, and those that native code entered through
// JNI, which no frame tells. It is suspended or the caller. without_top: but its innermost frame.
std::vector<mirror::Object*> CollectAppMonitors(Thread* thread, bool without_top = false)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  std::vector<mirror::Object*> monitors;
  std::unique_ptr<Context> context(Context::Create());
  StackVisitor::WalkStack(
      [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
        ArtMethod* method = visitor->GetMethod();
        if (method == nullptr || method->IsRuntimeMethod()) {
          return true;
        }
        const bool leave_out = without_top;
        without_top = false;
        if (!leave_out && !IsSharedClass(method->GetDeclaringClass())) {
          CollectMonitors(visitor, &monitors);
        }
        return true;
      },
      thread,
      context.get(),
      StackVisitor::StackWalkKind::kIncludeInlinedFrames);
  thread->GetJniEnv()->CollectEnteredMonitors(&monitors);
  return monitors;
}

bool IsLocksClass(ObjPtr<mirror::Class> klass) REQUIRES_SHARED(Locks::mutator_lock_) {
  std::string storage;
  const char* descriptor = klass->GetDescriptor(&storage);
  return klass->GetClassLoader() == nullptr &&
      (android::base::StartsWith(descriptor, "Ljava/util/concurrent/locks/") ||
       android::base::StartsWith(descriptor, "Ljava/util/concurrent/Semaphore"));
}

// A thread's wait in an untimed acquire of java.util.concurrent.
struct Acquire {
  // kReacquire: a condition takes its lock back.
  enum Kind { kNone, kAcquire, kReacquire, kInterruptible } kind = kNone;
  // The code that called java.util.concurrent.locks is an app's.
  bool for_app = false;
};

// The acquire that the thread is in: parked there, or the calling thread in the native that asks.
Acquire AcquireOf(Thread* thread, bool parked) REQUIRES_SHARED(Locks::mutator_lock_) {
  static constexpr const char* kPark[] = {"park", "park", "parkAndCheckInterrupt"};
  Acquire acquire;
  size_t at = 0;
  const size_t acquires_at = parked ? arraysize(kPark) : 1;
  std::unique_ptr<Context> context(Context::Create());
  StackVisitor::WalkStack(
      [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
        ArtMethod* method = visitor->GetMethod();
        if (method == nullptr || method->IsRuntimeMethod()) {
          return true;
        }
        ObjPtr<mirror::Class> klass = method->GetDeclaringClass();
        const size_t frame = at++;
        if (frame < acquires_at) {
          return !parked || strcmp(method->GetName(), kPark[frame]) == 0;
        }
        if (frame == acquires_at) {
          if (!IsLocksClass(klass)) {
            return false;
          }
          const std::string_view name = method->GetName();
          acquire.kind = name == "acquireQueued" || name == "doAcquireShared" ? Acquire::kAcquire :
              name == "doAcquireInterruptibly" || name == "doAcquireSharedInterruptibly"
                  ? Acquire::kInterruptible : Acquire::kNone;
          return acquire.kind != Acquire::kNone;
        }
        if (frame == acquires_at + 1 && acquire.kind == Acquire::kAcquire &&
            android::base::EndsWith(method->GetDeclaringClassDescriptor(), "$ConditionObject;")) {
          acquire.kind = Acquire::kReacquire;
        }
        if (IsLocksClass(klass)) {
          return true;
        }
        acquire.for_app = !IsSharedClass(klass);
        return false;
      },
      thread,
      context.get(),
      StackVisitor::StackWalkKind::kIncludeInlinedFrames);
  return acquire;
}

ObjPtr<mirror::Object> OwnerOf(ObjPtr<mirror::Object> sync) REQUIRES_SHARED(Locks::mutator_lock_) {
  return jni::DecodeArtField(
      WellKnownClasses::java_util_concurrent_locks_AbstractOwnableSynchronizer_exclusiveOwnerThread)
      ->GetObject(sync);
}

Thread* NativePeer(ObjPtr<mirror::Object> peer) REQUIRES_SHARED(Locks::mutator_lock_) {
  return reinterpret_cast64<Thread*>(
      jni::DecodeArtField(WellKnownClasses::java_lang_Thread_nativePeer)->GetLong(peer));
}

// Whether the thread that owns sync has ended, and so never releases it. A thread that releases it
// and then ends has given up the ownership first: hence the second read.
bool HasEndedOwner(ObjPtr<mirror::Object> sync) REQUIRES_SHARED(Locks::mutator_lock_) {
  ObjPtr<mirror::Object> owner = OwnerOf(sync);
  return owner != nullptr && NativePeer(owner) == nullptr && OwnerOf(sync) == owner;
}

// Sets the pending exception aside and puts it back.
class ScopedNoException {
 public:
  explicit ScopedNoException(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_)
      : self_(self), scope_(self), exception_(scope_.NewHandle(self->GetException())) {
    self->ClearException();
  }
  ~ScopedNoException() REQUIRES_SHARED(Locks::mutator_lock_) {
    if (exception_ != nullptr) {
      self_->SetException(exception_.Get());
    }
  }

 private:
  Thread* const self_;
  StackHandleScope<1> scope_;
  Handle<mirror::Throwable> exception_;
};

// Keeps the GC from moving objects. Waits for a GC that moves them, so it comes before the first
// suspended thread: that GC may be one of the thread's own.
class ScopedNoMovingGC {
 public:
  explicit ScopedNoMovingGC(Thread* self) : self_(self) {
    Runtime::Current()->GetHeap()->IncrementDisableMovingGC(self);
  }
  ~ScopedNoMovingGC() { Runtime::Current()->GetHeap()->DecrementDisableMovingGC(self_); }

 private:
  Thread* const self_;
};

// The caller holds the thread's wait mutex, or the thread is suspended.
void SetFree(StopState* state) {
  if (state->free_since == 0) {
    state->free_since = NanoTime();
  }
  state->free = true;
}

// The answer of a look: the shared objects among those that thread's app frames hold, and with
// them whether the thread is free. The thread is suspended or the caller.
void Decide(Thread* self, Thread* thread, const std::vector<mirror::Object*>& shared)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  JavaVMExt* vm = Runtime::Current()->GetJavaVM();
  std::vector<jobject> held;
  for (mirror::Object* object : shared) {
    held.push_back(vm->AddOwnGlobalRef(self, object));
  }
  StopState* state = thread->GetStopState();
  {
    MutexLock mu(self, *thread->GetWaitMutex());
    held.swap(state->held_shared);
    if (state->shared_initializers == 0 &&
        (state->held_shared.empty() || !state->monitors_count)) {
      SetFree(state);
    }
  }
  for (jobject object : held) {
    vm->DeleteGlobalRef(self, object);
  }
}

// What a look finds without a search. True when that is the whole answer.
bool DecideAtOnce(Thread* self, Thread* thread, const std::vector<mirror::Object*>& monitors)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  std::vector<mirror::Object*> shared;
  for (mirror::Object* object : monitors) {
    if (object->IsClass() && IsSharedClass(object->AsClass())) {
      shared.push_back(object);
    }
  }
  if (shared.empty() && !monitors.empty() && thread->GetStopState()->monitors_count) {
    return false;
  }
  Decide(self, thread, shared);
  return true;
}

// Those of the objects that the calling thread has locked which are shared or may be. The caller keeps
// the GC from moving objects.
std::vector<mirror::Object*> SharedAmong(Thread* self, const std::vector<mirror::Object*>& monitors)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  std::vector<mirror::Object*> shared;
  if (monitors.empty()) {
    return shared;
  }
  SharedObjectSearch search(self);
  for (mirror::Object* object : monitors) {
    search.Add(object);
  }
  search.Run();
  for (mirror::Object* object : monitors) {
    if (search.MayBeShared(search.Add(object))) {
      shared.push_back(object);
    }
  }
  search.LogIfCutShort();
  return shared;
}

void LookAgain(Thread* self, bool without_top) REQUIRES_SHARED(Locks::mutator_lock_) {
  ScopedNoException no_exception(self);
  ScopedNoMovingGC no_moving_gc(self);
  std::vector<mirror::Object*> monitors = CollectAppMonitors(self, without_top);
  // The answer for an object holds as long as its monitor is held. Without this a search that ends
  // undecided would run again at each exit from an inner block on the same object.
  std::vector<mirror::Object*> still_held;
  for (jobject held : self->GetStopState()->held_shared) {
    ObjPtr<mirror::Object> object = self->DecodeJObject(held);
    if (std::find(monitors.begin(), monitors.end(), object.Ptr()) != monitors.end()) {
      still_held.push_back(object.Ptr());
    }
  }
  if (!still_held.empty()) {
    Decide(self, self, still_held);
    return;
  }
  if (!DecideAtOnce(self, self, monitors)) {
    Decide(self, self, SharedAmong(self, monitors));
  }
}

// The ids of the threads of the run that aren't marked yet.
std::vector<uint32_t> UnmarkedThreads(Thread* self, void* tag) {
  std::vector<uint32_t> ids;
  MutexLock mu(self, *Locks::thread_list_lock_);
  for (Thread* thread : Runtime::Current()->GetThreadList()->GetList()) {
    if (thread->GetEmbedderTag() == tag && !thread->ReadFlag(kStopping)) {
      ids.push_back(thread->GetThreadId());
    }
  }
  return ids;
}

}  // namespace

void CollectMonitors(const StackVisitor* visitor, std::vector<mirror::Object*>* monitors) {
  ArtMethod* method = visitor->GetMethod();
  if (visitor->IsShadowFrame()) {
    CollectFrameMonitors(visitor->GetThread(), visitor->GetCurrentShadowFrame(), monitors);
  } else if (method->IsNative() && method->IsSynchronized()) {
    monitors->push_back(visitor->GetCurrentHandleScope(sizeof(void*))->GetReference(0));
  }
}

bool IsSharedClass(ObjPtr<mirror::Class> klass) {
  ObjPtr<mirror::ClassLoader> loader = klass->GetClassLoader();
  return loader == nullptr || loader == SystemLoader(Thread::Current());
}

bool IsAppFrameOnTop(Thread* self) {
  ArtMethod* method = self->GetCurrentMethod(nullptr, /*check_suspended=*/ true,
                                             /*abort_on_error=*/ false);
  return method != nullptr && !method->IsProxyMethod() &&
      !IsSharedClass(method->GetDeclaringClass());
}

bool PopsFrame(Thread* self, const ShadowFrame& frame) {
  return self->ReadFlag(kStopping) && self->GetStopState()->free &&
      !IsSharedClass(const_cast<ShadowFrame&>(frame).GetMethod()->GetDeclaringClass());
}

bool MayHoldShared(Thread* self) {
  bool app = false, shared_after = false, app_again = false;
  std::unique_ptr<Context> context(Context::Create());
  StackVisitor::WalkStack(
      [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
        ArtMethod* method = visitor->GetMethod();
        if (method == nullptr || method->IsRuntimeMethod() || method->IsProxyMethod()) {
          return true;
        }
        if (IsSharedClass(method->GetDeclaringClass())) {
          shared_after = app;
        } else {
          app_again = shared_after;
          app = true;
        }
        return !app_again;
      },
      self,
      context.get(),
      StackVisitor::StackWalkKind::kIncludeInlinedFrames);
  if (app_again) {
    return true;
  }
  ScopedNoMovingGC no_moving_gc(self);
  return !SharedAmong(self, CollectAppMonitors(self)).empty();
}

// The analysis can't see that the objects are locked.
void ReleaseMonitors(Thread* self, ShadowFrame* frame) NO_THREAD_SAFETY_ANALYSIS {
  ScopedNoException no_exception(self);
  if (frame->GetMethod()->MustCountLocks()) {
    frame->GetLockCountData().CheckAllMonitorsReleasedOrThrow(self);
    self->ClearException();
    return;
  }
  std::vector<mirror::Object*> monitors;
  CollectFrameMonitors(self, frame, &monitors);
  VariableSizedHandleScope scope(self);
  std::vector<Handle<mirror::Object>> handles;
  for (mirror::Object* object : monitors) {
    handles.push_back(scope.NewHandle(object));
  }
  for (Handle<mirror::Object> object : handles) {
    object->MonitorExit(self);
    self->ClearException();
  }
}

void MonitorReleased(Thread* self, ObjPtr<mirror::Object> obj, bool frame_ends) {
  if (self->GetStopState()->free) {
    return;
  }
  for (jobject held : self->GetStopState()->held_shared) {
    if (self->DecodeJObject(held) == obj) {
      LookAgain(self, frame_ends);
      return;
    }
  }
}

void FrameMonitorsReleased(Thread* self, bool frame_ends) {
  if (UNLIKELY(self->ReadFlag(kStopping)) && !self->GetStopState()->free) {
    LookAgain(self, frame_ends);
  }
}

bool LeavesMonitorEnter(Thread* self, bool app_frame) {
  StopState* state = self->GetStopState();
  return UNLIKELY(self->ReadFlag(kStopping)) && state->free && (app_frame || state->leave_wait);
}

void WaitsForMonitor(Thread* self, bool app_frame) {
  StopState* state = self->GetStopState();
  state->enter = app_frame ? MonitorEnterOf::kAppFrame : MonitorEnterOf::kSharedFrame;
}

void DoneWithMonitor(Thread* self) {
  StopState* state = self->GetStopState();
  state->enter = MonitorEnterOf::kNone;
  state->leave_wait = false;
}

bool LeavesWait(Thread* self, bool at_once) {
  StopState* state = self->GetStopState();
  return UNLIKELY(self->ReadFlag(kStopping)) && state->free && (at_once || !state->monitors_count);
}

bool LeavesAcquire(Thread* self, ObjPtr<mirror::Object> sync) {
  if (!LeavesWait(self, /*at_once=*/ true)) {
    return false;
  }
  if (self->GetStopState()->leave_wait.exchange(false)) {
    return true;
  }
  const Acquire acquire = AcquireOf(self, /*parked=*/ false);
  return acquire.for_app || (acquire.kind != Acquire::kReacquire && HasEndedOwner(sync));
}

void MayEndInterruption(Thread* self) {
  if (LIKELY(!self->ReadFlag(kStopping)) || !self->GetStopState()->throws ||
      !self->GetStopState()->free) {
    return;
  }
  for (ObjPtr<mirror::Class> klass = self->GetException()->GetClass(); klass != nullptr;
       klass = klass->GetSuperClass()) {
    if (klass->GetClassLoader() == nullptr &&
        (klass->DescriptorEquals("Ljava/lang/InterruptedException;") ||
         klass->DescriptorEquals("Ljava/io/InterruptedIOException;") ||
         klass->DescriptorEquals("Ljava/nio/channels/ClosedByInterruptException;"))) {
      self->SetException(Runtime::Current()->GetPreAllocatedThreadDeath());
      return;
    }
  }
}

bool HasInitializerStack(Thread* self) {
  const StopState* state = self->GetStopState();
  if (state->shared_initializers != 0 || state->stack_reserve == 0 || self->IsHandlingStackOverflow()) {
    return true;
  }
  bool implicit_check = !Runtime::Current()->ExplicitStackOverflowChecks();
  uint8_t* end = self->GetStackEndForInterpreter(implicit_check) - state->stack_reserve;
  return reinterpret_cast<uint8_t*>(__builtin_frame_address(0)) >= end + kInitializerStack;
}

// For the count of shared initializers. The throw of a StackOverflowError sets it itself once it is done.
static void SetStackEnd(Thread* self) {
  if (!self->IsHandlingStackOverflow()) {
    self->ResetDefaultStackEnd();
  }
}

void ScopedSharedInitializer::Begin() {
  begun_ = true;
  StopState* state = self_->GetStopState();
  if (!self_->ReadFlag(kStopping)) {
    if (state->shared_initializers++ == 0) {
      SetStackEnd(self_);
    }
    return;
  }
  MutexLock mu(self_, *self_->GetWaitMutex());
  if (state->shared_initializers++ == 0) {
    SetStackEnd(self_);
  }
  if (state->free) {
    state->free = false;
    state->interrupt_put_aside |= self_->IsInterrupted();
    self_->SetInterrupted(false);
  }
}

void ScopedSharedInitializer::End() {
  StopState* state = self_->GetStopState();
  if (!self_->ReadFlag(kStopping)) {
    if (--state->shared_initializers == 0) {
      SetStackEnd(self_);
    }
    return;
  }
  bool interrupted;
  {
    MutexLock mu(self_, *self_->GetWaitMutex());
    if (--state->shared_initializers != 0) {
      return;
    }
    SetStackEnd(self_);
    interrupted = state->interrupt_put_aside;
    state->interrupt_put_aside = false;
  }
  LookAgain(self_, /*without_top=*/ false);
  if (interrupted) {
    self_->SetInterrupted(true);
  }
}

void ThreadEnds(Thread* self) {
  std::vector<jobject> held;
  {
    // A kick may be at this thread until it leaves the thread list.
    MutexLock list(self, *Locks::thread_list_lock_);
    MutexLock mu(self, *self->GetWaitMutex());
    StopState* state = self->GetStopState();
    held.swap(state->held_shared);
    if (state->handled_blocker != nullptr) {
      held.push_back(state->handled_blocker);
      state->handled_blocker = nullptr;
    }
    state->ended = true;
  }
  for (jobject object : held) {
    Runtime::Current()->GetJavaVM()->DeleteGlobalRef(self, object);
  }
}

namespace {

// Marks and looks at the threads of the run. Leaves out those that reach no suspend point in time:
// they are looked at in a later call.
void MarkThreads(Thread* self, void* tag, const std::string& name, uint64_t suspend_ns)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  const uint64_t start = NanoTime();
  size_t marked = 0, held = 0, references = 0;
  uint64_t search_ns = 0;
  std::string held_by;
  std::vector<uint32_t> not_now;
  ScopedNoMovingGC no_moving_gc(self);
  for (;;) {
    std::vector<uint32_t> ids = UnmarkedThreads(self, tag);
    ids.erase(std::remove_if(ids.begin(), ids.end(), [&](uint32_t id) {
      return std::find(not_now.begin(), not_now.end(), id) != not_now.end();
    }), ids.end());
    if (ids.empty()) {
      break;
    }
    struct Waiting {
      Thread* thread;
      std::vector<size_t> monitors;  // indexes in the search
    };
    std::vector<Waiting> waiting;
    SharedObjectSearch search(self);
    ThreadList* threads = Runtime::Current()->GetThreadList();
    auto count = [&](Thread* thread) REQUIRES_SHARED(Locks::mutator_lock_) {
      marked++;
      if (!thread->GetStopState()->free) {
        held++;
        for (jobject object : thread->GetStopState()->held_shared) {
          held_by += " " + self->DecodeJObject(object)->PrettyTypeOf();
        }
      }
    };
    for (uint32_t id : ids) {
      Thread* thread = self;
      if (id != self->GetThreadId()) {
        bool timed_out;
        thread = threads->SuspendThreadWithin(self, id, suspend_ns, &timed_out);
        if (timed_out) {
          not_now.push_back(id);
        }
        if (thread == nullptr) {
          continue;
        }
      }
      bool resume = thread != self;
      // The id may be another thread's by now, and this one may have left the run.
      if (thread->GetEmbedderTag() == tag && !thread->ReadFlag(kStopping)) {
        thread->MarkAsStopping();
        std::vector<mirror::Object*> monitors = CollectAppMonitors(thread);
        if (DecideAtOnce(self, thread, monitors)) {
          count(thread);
        } else {
          Waiting entry{thread, {}};
          for (mirror::Object* object : monitors) {
            entry.monitors.push_back(search.Add(object));
          }
          waiting.push_back(std::move(entry));
          resume = false;
        }
      }
      if (resume) {
        threads->Resume(thread);
      }
    }
    if (!waiting.empty()) {
      const uint64_t search_start = NanoTime();
      search.Run();
      search_ns += NanoTime() - search_start;
      references += search.references();
      for (const Waiting& entry : waiting) {
        std::vector<mirror::Object*> shared;
        for (size_t target : entry.monitors) {
          if (search.MayBeShared(target)) {
            shared.push_back(search.Get(target));
          }
        }
        Decide(self, entry.thread, shared);
        count(entry.thread);
        if (entry.thread != self) {
          threads->Resume(entry.thread);
        }
      }
      search.LogIfCutShort();
    }
  }
  if (marked != 0) {
    LOG(INFO) << "stop: " << marked << " threads of " << name << " in "
              << PrettyDuration(NanoTime() - start) << ", " << held << " held back"
              << (held_by.empty() ? "" : " by") << held_by << "; the search: " << references
              << " references in " << PrettyDuration(search_ns);
  }
}

// A run whose threads are ending.
struct Run {
  Run(void* run_tag, const std::string& run_name)
      : tag(run_tag), name(run_name), ended_at(NanoTime()), next_kick(ended_at) {}

  void* const tag;
  const std::string name;
  const uint64_t ended_at;
  uint64_t next_kick;
  bool busy = true;  // a thread marks or kicks it; guarded by Runs::lock
  bool left_over_logged = false;
};

// Runs Thread.interrupt for a thread in a channel or selector operation: its Thread.blocker runs
// Java code, the app's too, and may hang.
struct Helper {
  void* tag;
  jobject target;   // the Thread, a global reference
  jobject blocker;  // the target's StopState::handled_blocker, only to compare
};

struct Runs {
  Mutex lock{"runs that end", kTopLockLevel};  // the level that a thread without a Thread may take
  ConditionVariable changed{"runs that end changed", lock};
  std::vector<std::unique_ptr<Run>> runs GUARDED_BY(lock);
  // Helpers that got no thread or couldn't attach: the next kick makes others.
  std::vector<std::unique_ptr<Helper>> failed_helpers GUARDED_BY(lock);
};

Runs* GetRuns() {
  static Runs* runs = new Runs;
  return runs;
}

bool StartThread(void* (*body)(void*), void* arg) {
  pthread_attr_t attr;
  CHECK_PTHREAD_CALL(pthread_attr_init, (&attr), "a thread of the stop");
  CHECK_PTHREAD_CALL(pthread_attr_setstacksize, (&attr, 1 * MB), "a thread of the stop");
  CHECK_PTHREAD_CALL(pthread_attr_setdetachstate, (&attr, PTHREAD_CREATE_DETACHED),
                     "a thread of the stop");
  pthread_t thread;
  int error = pthread_create(&thread, &attr, body, arg);
  CHECK_PTHREAD_CALL(pthread_attr_destroy, (&attr), "a thread of the stop");
  if (error != 0) {
    LOG(ERROR) << "stop: no thread: " << strerror(error);
  }
  return error == 0;
}

// self: null on a thread that isn't attached.
void HelperFailed(Thread* self, std::unique_ptr<Helper> helper) {
  Runs* all = GetRuns();
  MutexLock mu(self, all->lock);
  all->failed_helpers.push_back(std::move(helper));
  all->changed.Broadcast(self);
}

void* RunHelper(void* arg) {
  std::unique_ptr<Helper> helper(static_cast<Helper*>(arg));
  Runtime* runtime = Runtime::Current();
  if (failing_helpers == 2 ||
      !runtime->AttachCurrentThread("App stop helper", /*as_daemon=*/ true,
                                    runtime->GetSystemThreadGroup(), /*create_peer=*/ true)) {
    HelperFailed(/*self=*/ nullptr, std::move(helper));
    return nullptr;
  }
  Thread* self = Thread::Current();
  {
    ScopedObjectAccess soa(self);
    {
      MutexLock mu(self, *Locks::thread_list_lock_);
      self->SetEmbedderTag(helper->tag);
    }
    self->MarkAsStopping();
    Decide(self, self, {});
  }
  JNIEnv* env = self->GetJniEnv();
  env->CallNonvirtualVoidMethod(helper->target, WellKnownClasses::java_lang_Thread,
                                WellKnownClasses::java_lang_Thread_interrupt);
  if (env->ExceptionCheck()) {
    ScopedObjectAccess soa(self);
    // the helper is stopped at an app's own code in the channel, as any thread of the run is
    if (self->GetException() != Runtime::Current()->GetPreAllocatedThreadDeath()) {
      LOG(ERROR) << "stop: a thread's interrupt threw " << self->GetException()->Dump();
    }
    self->ClearException();
  }
  env->DeleteGlobalRef(helper->target);
  runtime->DetachCurrentThread();
  return nullptr;
}

// The monitor that a thread waits to own in a monitor-enter, null for a thin lock.
Monitor* FatMonitorOf(mirror::Object* object) REQUIRES_SHARED(Locks::mutator_lock_) {
  LockWord word = object->GetLockWord(/*as_volatile=*/ true);
  return word.GetState() == LockWord::kFatLocked ? word.FatLockMonitor() : nullptr;
}

// The lock a thread waits for without an end, and its owner.
struct LockWait {
  mirror::Object* lock = nullptr;  // null: no such wait, or one that ends by itself
  Thread* owner = nullptr;
  bool may_give_up = false;
};

LockWait LockWaitOf(Thread* thread)
    REQUIRES_SHARED(Locks::mutator_lock_) REQUIRES(Locks::thread_list_lock_) {
  StopState* state = thread->GetStopState();
  LockWait wait;
  if (state->leave_wait) {
    return wait;
  }
  if (mirror::Object* object = thread->GetMonitorEnterObject()) {
    if (state->free && state->enter == MonitorEnterOf::kAppFrame) {
      return wait;
    }
    LockWord word = object->GetLockWord(/*as_volatile=*/ true);
    wait.lock = object;
    wait.owner = word.GetState() == LockWord::kThinLocked
        ? Runtime::Current()->GetThreadList()->FindThreadByThreadId(word.ThinLockOwner())
        : word.GetState() == LockWord::kFatLocked ? word.FatLockMonitor()->GetOwner() : nullptr;
    wait.may_give_up = state->free && state->enter == MonitorEnterOf::kSharedFrame;
    return wait;
  }
  mirror::Object* peer = thread->IsStillStarting() ? nullptr : thread->GetPeerFromOtherThread();
  ObjPtr<mirror::Object> sync = peer == nullptr ? nullptr :
      jni::DecodeArtField(WellKnownClasses::java_lang_Thread_parkBlocker)->GetObject(peer);
  if (sync == nullptr || !sync->InstanceOf(jni::DecodeArtField(
          WellKnownClasses::java_util_concurrent_locks_AbstractOwnableSynchronizer_exclusiveOwnerThread)
          ->GetDeclaringClass())) {
    return wait;
  }
  ObjPtr<mirror::Object> owner = OwnerOf(sync);
  if (owner == nullptr) {
    return wait;
  }
  Thread* self = Thread::Current();
  ThreadList* threads = Runtime::Current()->GetThreadList();
  Acquire acquire;
  if (threads->KeepSuspended(self, thread)) {
    acquire = AcquireOf(thread, /*parked=*/ true);
    threads->LetRun(self, thread);
  }
  if (acquire.kind == Acquire::kNone ||
      (state->free && (acquire.for_app || acquire.kind == Acquire::kInterruptible))) {
    return wait;
  }
  wait.lock = sync.Ptr();
  wait.owner = NativePeer(owner);
  wait.may_give_up = state->free && acquire.kind == Acquire::kAcquire;
  return wait;
}

// How many threads are in the deadlock that start is part of and may give up its wait in: each waits
// for the next one's lock and none gives up by itself. 0 for none. Certain with all threads
// suspended.
size_t DeadlockOf(Thread* start, const std::list<Thread*>& alive)
    REQUIRES_SHARED(Locks::mutator_lock_) REQUIRES(Locks::thread_list_lock_) {
  if (!LockWaitOf(start).may_give_up) {
    return 0;
  }
  std::vector<Thread*> chain;
  Thread* thread = start;
  do {
    const LockWait wait = LockWaitOf(thread);
    if (wait.lock == nullptr) {
      return 0;
    }
    chain.push_back(thread);
    thread = wait.owner;
    // An owner that isn't in the list has ended.
    if (std::find(alive.begin(), alive.end(), thread) == alive.end() ||
        (thread != start && std::find(chain.begin(), chain.end(), thread) != chain.end())) {
      return 0;
    }
  } while (thread != start);
  return chain.size();
}

// Tells one thread of each deadlock that these are part of to give up its wait.
void BreakDeadlocks(Thread* self, const std::vector<uint32_t>& ids)
    REQUIRES(!Locks::mutator_lock_) {
  ScopedSuspendAll suspended("A deadlock of threads that end");
  MutexLock mu(self, *Locks::thread_list_lock_);
  ThreadList* threads = Runtime::Current()->GetThreadList();
  const std::list<Thread*> alive = threads->GetList();
  for (uint32_t id : ids) {
    Thread* thread = threads->FindThreadByThreadId(id);
    const size_t length = thread == nullptr ? 0 : DeadlockOf(thread, alive);
    if (length == 0) {
      continue;
    }
    mirror::Object* lock = LockWaitOf(thread).lock;
    LOG(WARNING) << "stop: a deadlock of " << length << " threads, "
                 << thread->GetNameOfPeer() << " gives up " << lock->PrettyTypeOf();
    thread->GetStopState()->leave_wait = true;
    if (thread->GetMonitorEnterObject() == nullptr) {
      // Parked: the first thing it does now is to ask LeavesAcquire, so the order can't be another
      // wait's.
      thread->KickInterrupt(self);
    } else if (Monitor* monitor = FatMonitorOf(lock)) {
      monitor->WakeContenders(self);
    }
  }
}

// Frees the threads that monitors hold past the deadline, and breaks the deadlocks of the free ones.
// Comes before the kicks: a thread that one has just woken isn't in its wait.
void PastDeadline(Thread* self, Run* run) REQUIRES(!Locks::mutator_lock_) {
  std::vector<uint32_t> deadlocked;
  {
    ScopedObjectAccess soa(self);
    MutexLock mu(self, *Locks::thread_list_lock_);
    const std::list<Thread*> alive = Runtime::Current()->GetThreadList()->GetList();
    for (Thread* thread : alive) {
      StopState* state = thread->GetStopState();
      if (thread->GetEmbedderTag() != run->tag || !thread->ReadFlag(kStopping) || state->ended) {
        continue;
      }
      {
        MutexLock wait(self, *thread->GetWaitMutex());
        if (state->monitors_count) {
          state->monitors_count = false;
          if (state->shared_initializers == 0) {
            SetFree(state);
          }
        }
      }
      if (DeadlockOf(thread, alive) != 0) {
        deadlocked.push_back(thread->GetThreadId());
      }
    }
  }
  if (!deadlocked.empty()) {
    BreakDeadlocks(self, deadlocked);
  }
}

size_t CountBirths(Thread* self, const Run& run) REQUIRES(!Locks::runtime_shutdown_lock_) {
  MutexLock mu(self, *Locks::runtime_shutdown_lock_);
  const std::vector<Thread*>& births = Runtime::Current()->AppThreadsBeingBorn();
  return std::count_if(births.begin(), births.end(),
                       [&](Thread* thread) { return thread->GetEmbedderTag() == run.tag; });
}

// Kicks each thread of the run that is free. False when none is left.
bool Kick(Thread* self, Run* run) REQUIRES(!Locks::mutator_lock_) {
  const uint64_t now = NanoTime();
  if (now - run->ended_at >= kDeadlineNs) {
    PastDeadline(self, run);
  }
  size_t threads_left = CountBirths(self, *run); // before the list, which they go to
  std::vector<std::unique_ptr<Helper>> helpers, failed;
  {
    Runs* all = GetRuns();
    MutexLock mu(self, all->lock);
    failed.swap(all->failed_helpers);  // any run's: this may be the last kick
  }
  {
    ScopedObjectAccess soa(self);
    JavaVMExt* vm = Runtime::Current()->GetJavaVM();
    std::vector<jobject> to_delete;
    for (const std::unique_ptr<Helper>& helper : failed) {
      to_delete.push_back(helper->target);
    }
    {
      MutexLock mu(self, *Locks::thread_list_lock_);
      const std::list<Thread*> alive = Runtime::Current()->GetThreadList()->GetList();
      for (Thread* thread : alive) {
        StopState* state = thread->GetStopState();
        if (state->handled_blocker != nullptr &&
            std::any_of(failed.begin(), failed.end(), [&](const std::unique_ptr<Helper>& helper) {
              return helper->blocker == state->handled_blocker;
            })) {
          to_delete.push_back(state->handled_blocker);
          state->handled_blocker = nullptr;
        }
        if (thread->GetEmbedderTag() != run->tag) {
          continue;
        }
        threads_left++;
        // The mark comes before the look, and the look is over when the thread runs again.
        if (!thread->ReadFlag(kStopping) || state->ended) {
          continue;
        }
        {
          MutexLock wait(self, *thread->GetWaitMutex());
          if (!state->free) {
            continue;
          }
          if (now >= state->free_since + kInterruptionsNs) {
            state->throws = true;
          }
        }
        if (thread->KickInterrupt(self) && state->handled_blocker != nullptr) {
          // It got out of the operation, and may be in the next one on the same channel.
          to_delete.push_back(state->handled_blocker);
          state->handled_blocker = nullptr;
        }
        if (mirror::Object* entered = thread->GetMonitorEnterObject()) {
          if (Monitor* monitor = FatMonitorOf(entered)) {
            monitor->WakeContenders(self);
          }
        }
        mirror::Object* peer =
            thread->IsStillStarting() ? nullptr : thread->GetPeerFromOtherThread();
        ObjPtr<mirror::Object> blocker = peer == nullptr ? nullptr :
            jni::DecodeArtField(WellKnownClasses::java_lang_Thread_blocker)->GetObject(peer);
        if (blocker != nullptr && (state->handled_blocker == nullptr ||
                                   self->DecodeJObject(state->handled_blocker) != blocker)) {
          if (state->handled_blocker != nullptr) {
            to_delete.push_back(state->handled_blocker);
          }
          state->handled_blocker = vm->AddOwnGlobalRef(self, blocker);
          helpers.emplace_back(
              new Helper{run->tag, vm->AddOwnGlobalRef(self, peer), state->handled_blocker});
        }
      }
    }
    for (jobject object : to_delete) {
      vm->DeleteGlobalRef(self, object);
    }
  }
  for (std::unique_ptr<Helper>& helper : helpers) {
    if (failing_helpers != 1 && StartThread(&RunHelper, helper.get())) {
      helper.release();
    } else {
      HelperFailed(self, std::move(helper));
    }
  }
  return threads_left != 0;
}

// Reports a thread that is still there: where it is, and the shared objects it keeps locked.
void LogLeftOver(Thread* self, const Run& run, uint32_t id) REQUIRES_SHARED(Locks::mutator_lock_) {
  ScopedNoMovingGC no_moving_gc(self);
  bool timed_out;
  ThreadList* threads = Runtime::Current()->GetThreadList();
  Thread* thread = threads->SuspendThreadWithin(self, id, kStopSuspendNs, &timed_out);
  if (thread == nullptr) {
    if (timed_out) {
      std::string name;
      {
        MutexLock mu(self, *Locks::thread_list_lock_);
        thread = threads->FindThreadByThreadId(id);
        if (thread == nullptr) {
          return;
        }
        name = thread->GetNameOfPeer();
      }
      LOG(WARNING) << "stop: thread \"" << name << "\" of " << run.name
                   << " is left over: it reaches no suspend point";
    }
    return;
  }
  if (thread->GetEmbedderTag() == run.tag) {
    struct Locked {
      size_t target;
      std::string frame;
      bool by_app;
    };
    std::vector<Locked> locked;
    std::string top, app, initializer;
    SharedObjectSearch search(self);
    std::unique_ptr<Context> context(Context::Create());
    StackVisitor::WalkStack(
        [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
          ArtMethod* method = visitor->GetMethod();
          if (method == nullptr || method->IsRuntimeMethod()) {
            return true;
          }
          const bool shared = IsSharedClass(method->GetDeclaringClass());
          std::string pretty = method->PrettyMethod();
          if (top.empty()) {
            top = pretty;
          }
          if (app.empty() && !shared) {
            app = pretty;
          }
          if (shared && method->IsClassInitializer() && initializer.empty()) {
            initializer = method->GetDeclaringClass()->PrettyClass();
          }
          std::vector<mirror::Object*> monitors;
          CollectMonitors(visitor, &monitors);
          for (mirror::Object* object : monitors) {
            locked.push_back({search.Add(object), pretty, !shared});
          }
          return true;
        },
        thread,
        context.get(),
        StackVisitor::StackWalkKind::kIncludeInlinedFrames);
    std::vector<mirror::Object*> entered;
    thread->GetJniEnv()->CollectEnteredMonitors(&entered);
    for (mirror::Object* object : entered) {
      locked.push_back({search.Add(object), "JNI's MonitorEnter", /*by_app=*/ true});
    }
    if (!locked.empty()) {
      search.Run();
    }
    std::ostringstream line;
    line << "stop: thread \"";
    {
      MutexLock mu(self, *Locks::thread_list_lock_);
      line << thread->GetNameOfPeer();
    }
    line << "\" of " << run.name << " is left over: " << thread->GetState() << " in "
         << (top.empty() ? "native code" : top);
    if (!app.empty() && app != top) {
      line << ", below the app's " << app;
    }
    for (const Locked& entry : locked) {
      if (search.MayBeShared(entry.target)) {
        line << (search.IsShared(entry.target) ? "; holds a shared " : "; holds a perhaps shared ")
             << search.Get(entry.target)->PrettyTypeOf() << ", taken by "
             << (entry.by_app ? "app" : "shared") << " code in " << entry.frame;
      }
    }
    if (!initializer.empty()) {
      line << "; in the initializer of " << initializer;
    }
    LOG(WARNING) << line.str();
  }
  threads->Resume(thread);
}

void LogLeftOver(Thread* self, const Run& run) {
  if (size_t births = CountBirths(self, run)) {
    LOG(WARNING) << "stop: " << births << " threads of " << run.name << " are left over: they are still being made";
  }
  std::vector<uint32_t> ids;
  {
    MutexLock mu(self, *Locks::thread_list_lock_);
    for (Thread* thread : Runtime::Current()->GetThreadList()->GetList()) {
      if (thread->GetEmbedderTag() == run.tag) {
        ids.push_back(thread->GetThreadId());
      }
    }
  }
  ScopedObjectAccess soa(self);
  for (uint32_t id : ids) {
    LogLeftOver(self, run, id);
  }
}

// The one thread that kicks all runs. It lives as long as the VM, so that no run needs a new one.
void* RunKicks(void*) {
  Runs* all = GetRuns();
  Runtime* runtime = Runtime::Current();
  // Without a peer: it calls no Java code.
  if (!runtime->AttachCurrentThread("App stop", /*as_daemon=*/ true, /*thread_group=*/ nullptr,
                                    /*create_peer=*/ false)) {
    return nullptr;  // the VM shuts down
  }
  Thread* self = Thread::Current();
  all->lock.Lock(self);
  for (;;) {
    if (all->runs.empty()) {
      if (all->failed_helpers.empty()) {
        all->changed.Wait(self);
        continue;
      }
      // Their targets have ended, and would stay in memory with their run.
      std::vector<std::unique_ptr<Helper>> failed;
      failed.swap(all->failed_helpers);
      all->lock.Unlock(self);
      for (const std::unique_ptr<Helper>& helper : failed) {
        self->GetJniEnv()->DeleteGlobalRef(helper->target);
      }
      all->lock.Lock(self);
      continue;
    }
    const uint64_t now = NanoTime();
    uint64_t next = now + kLateKickNs;
    Run* run = nullptr;
    for (const std::unique_ptr<Run>& candidate : all->runs) {
      if (candidate->busy) {
        continue;
      }
      if (candidate->next_kick <= now) {
        run = candidate.get();
        break;
      }
      next = std::min(next, candidate->next_kick);
    }
    if (run == nullptr) {
      all->changed.TimedWait(self, NsToMs(next - now) + 1, 0);
      continue;
    }
    run->busy = true;
    all->lock.Unlock(self);
    {
      ScopedObjectAccess soa(self);
      MarkThreads(self, run->tag, run->name, kKickSuspendNs);
    }
    const bool goes_on = Kick(self, run);
    const uint64_t age = NanoTime() - run->ended_at;
    if (goes_on && age >= kLeftOverNs && !run->left_over_logged) {
      run->left_over_logged = true;
      LogLeftOver(self, *run);
    }
    all->lock.Lock(self);
    run->busy = false;
    run->next_kick = NanoTime() + (age < kLeftOverNs ? kKickNs : kLateKickNs);
    all->changed.Broadcast(self);
    if (!goes_on) {
      all->runs.erase(std::find_if(all->runs.begin(), all->runs.end(),
                                   [&](const std::unique_ptr<Run>& r) { return r.get() == run; }));
    }
  }
}

}  // namespace

std::atomic<int> failing_helpers(0);

bool StartKicks() { return StartThread(&RunKicks, nullptr); }

void StopRun(Thread* self, void* tag, const std::string& name) {
  Runtime::Current()->SetAsyncExceptionsThrown();
  Runs* all = GetRuns();
  Run* run = nullptr;
  {
    MutexLock mu(self, all->lock);
    for (;;) {
      auto it = std::find_if(all->runs.begin(), all->runs.end(),
                             [&](const std::unique_ptr<Run>& r) { return r->tag == tag; });
      if (it == all->runs.end()) {
        all->runs.emplace_back(new Run(tag, name));
        run = all->runs.back().get();
        break;
      }
      if (!(*it)->busy) {
        run = it->get();
        run->busy = true;
        break;
      }
      all->changed.Wait(self);
    }
  }
  {
    ScopedObjectAccess soa(self);
    MarkThreads(self, tag, name, kStopSuspendNs);
  }
  const bool goes_on = Kick(self, run);
  MutexLock mu(self, all->lock);
  run->busy = false;
  run->next_kick = NanoTime() + kKickNs;
  if (!goes_on) {
    all->runs.erase(std::find_if(all->runs.begin(), all->runs.end(),
                                 [&](const std::unique_ptr<Run>& r) { return r.get() == run; }));
  }
  all->changed.Broadcast(self);
}

void MarkCurrentThread(Thread* self) {
  {
    MutexLock mu(self, *self->GetWaitMutex());
    self->GetStopState()->monitors_count = false;
  }
  self->MarkAsStopping();
  Decide(self, self, {});
}

void StopCurrentThread(Thread* self) {
  Runtime::Current()->SetAsyncExceptionsThrown();
  bool in_initializer;
  {
    ScopedObjectAccess soa(self);
    MarkCurrentThread(self);
    in_initializer = self->GetStopState()->shared_initializers != 0;
  }
  while (in_initializer) {
    pause();
  }
}

void RunNoAppCode(Thread* self) {
  Runtime::Current()->SetAsyncExceptionsThrown();
  ScopedObjectAccess soa(self);
  self->MarkAsStopping();
  Decide(self, self, {});
}

}  // namespace app_stop
}  // namespace art
