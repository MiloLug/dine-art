/* SPDX-License-Identifier: MIT */
#include "app_stop_check.h"

#include <algorithm>
#include <memory>
#include <vector>

#include "app_stop.h"
#include "arch/context.h"
#include "art_method-inl.h"
#include "base/mutex-inl.h"
#include "gc/heap-visit-objects-inl.h"
#include "jni/jni_env_ext.h"
#include "lock_word.h"
#include "mirror/object-inl.h"
#include "monitor.h"
#include "runtime.h"
#include "scoped_thread_state_change-inl.h"
#include "stack.h"
#include "thread-inl.h"
#include "thread_list.h"

namespace art {
namespace {

struct Holder {
  Thread* thread;
  std::vector<mirror::Object*> locked;
};

class CollectRoots : public SingleRootVisitor {
 public:
  explicit CollectRoots(std::vector<mirror::Object*>* objects) : objects_(objects) {}
  void VisitRoot(mirror::Object* object, const RootInfo&) override { objects_->push_back(object); }

 private:
  std::vector<mirror::Object*>* const objects_;
};

size_t CountOwnerless() REQUIRES(Locks::mutator_lock_) {
  std::vector<Holder> holders;
  ThreadList* threads = Runtime::Current()->GetThreadList();
  MutexLock mu(Thread::Current(), *Locks::thread_list_lock_);
  for (Thread* thread : threads->GetList()) {
    holders.push_back({thread, {}});
    std::vector<mirror::Object*>* locked = &holders.back().locked;
    if (thread->GetJniEnv() != nullptr) {
      CollectRoots roots(locked);
      thread->GetJniEnv()->VisitMonitorRoots(&roots, RootInfo(kRootVMInternal));
    }
    std::unique_ptr<Context> context(Context::Create());
    StackVisitor::WalkStack(
        [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
          ArtMethod* method = visitor->GetMethod();
          if (method != nullptr && !method->IsRuntimeMethod()) {
            app_stop::CollectMonitors(visitor, locked);
          }
          return true;
        },
        thread,
        context.get(),
        StackVisitor::StackWalkKind::kIncludeInlinedFrames);
  }
  size_t count = 0;
  Runtime::Current()->GetHeap()->VisitObjectsPaused([&](mirror::Object* object)
      REQUIRES_SHARED(Locks::mutator_lock_) {
    LockWord word = object->GetLockWord(/*as_volatile=*/ false);
    auto holder = holders.end();
    if (word.GetState() == LockWord::kThinLocked) {
      holder = std::find_if(holders.begin(), holders.end(), [&](const Holder& h) {
        return h.thread->GetThreadId() == word.ThinLockOwner();
      });
    } else if (word.GetState() == LockWord::kFatLocked &&
               word.FatLockMonitor()->GetOwner() != nullptr) {
      holder = std::find_if(holders.begin(), holders.end(), [&](const Holder& h) {
        return h.thread == word.FatLockMonitor()->GetOwner();
      });
    } else {
      return;
    }
    if (holder == holders.end() ||
        std::find(holder->locked.begin(), holder->locked.end(), object) == holder->locked.end()) {
      LOG(WARNING) << "a monitor that nobody will release: " << object->PrettyTypeOf() << ", "
                   << (holder == holders.end() ? "its owner has ended" : "no frame has locked it");
      count++;
    }
  });
  return count;
}

}  // namespace
}  // namespace art

extern "C" void art_fail_stop_helpers(int what) { art::app_stop::failing_helpers = what; }

extern "C" size_t art_count_ownerless_monitors(JNIEnv*) {
  art::ScopedSuspendAll suspended(__FUNCTION__);
  return art::CountOwnerless();
}
