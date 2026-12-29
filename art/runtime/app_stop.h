/* SPDX-License-Identifier: MIT */
// Ending the threads of one app's run in a VM that runs several apps (-Xone-process).
#ifndef ART_RUNTIME_APP_STOP_H_
#define ART_RUNTIME_APP_STOP_H_

#include <atomic>
#include <string>
#include <vector>

#include "base/globals.h"
#include "base/locks.h"
#include "jni.h"
#include "obj_ptr.h"

namespace art {

class ArtMethod;
class ShadowFrame;
class StackVisitor;
class Thread;

namespace mirror {
class Class;
class Object;
}  // namespace mirror

// What a thread's monitor-enter in the interpreter waits as.
enum class MonitorEnterOf : uint8_t { kNone, kAppFrame, kSharedFrame };

// With -Xone-process, what the initializer of a shared class has of the stack at least, nested ones
// included, on a thread with a reserve; dine-0056-initializer-stack measures them.
constexpr size_t kInitializerStack = 128 * KB;
// What ordinary Java code leaves free for it. The rest is for native code before its first use of a class.
constexpr size_t kStackReserve = kInitializerStack + 64 * KB;

// A thread's part in the stop. Unless it says otherwise, a member is written under the thread's
// wait mutex, or by the thread's own marker while the thread is suspended.
struct StopState {
  // A marked thread (Thread's kStopping) that nothing holds back: its app frames end at the next
  // poll and the kicks reach it. Unset, the thread runs on as if its run hadn't ended.
  std::atomic<bool> free{false};
  // Since when, in nanoseconds; set once. An initializer that holds the thread again changes nothing.
  uint64_t free_since = 0;
  // Interruptions that shared code gets are ThreadDeath from now on.
  std::atomic<bool> throws{false};
  // Whether monitors of shared objects that app frames hold keep the thread from being free.
  std::atomic<bool> monitors_count{true};
  // Initializers of shared classes on the stack; written by the thread alone, counted from its start.
  uint32_t shared_initializers = 0;
  // kStackReserve; 0 without -Xone-process and on a thread that attached with too little stack for it.
  // Only the thread itself uses it.
  size_t stack_reserve = 0;
  // An interruption that waits for the end of the initializers.
  bool interrupt_put_aside = false;
  // The thread's own code has ended and it leaves the VM: no kick is for it any more.
  bool ended = false;
  // Global references to the locked objects that hold the thread back: those that the last search
  // found shared or didn't decide.
  std::vector<jobject> held_shared;

  // The contended monitor-enter, written by the thread.
  std::atomic<MonitorEnterOf> enter{MonitorEnterOf::kNone};
  // This monitor-enter or acquire gives up, to break a deadlock. Set with all threads suspended.
  std::atomic<bool> leave_wait{false};

  // The kicks' own: a global reference to the Thread.blocker that has a helper.
  jobject handled_blocker = nullptr;
};

namespace app_stop {

// Ends the threads of the run with this tag, whose CleanupDomain says already that it has ended:
// marks and looks at each, kicks once and leaves the later kicks to a thread of the VM's own.
void StopRun(Thread* self, void* tag, const std::string& name)
    REQUIRES(!Locks::thread_list_lock_, !Locks::mutator_lock_);

// Starts the thread of the later kicks, once per VM.
bool StartKicks();

// Marks the calling thread; monitors don't hold it back. Doesn't return while the initializer of a
// shared class is on the stack: a failed one would break the class for every app.
void StopCurrentThread(Thread* self) REQUIRES(!Locks::mutator_lock_);

// The marking alone. It never waits, so the caller may hold locks above its wait mutex; such an
// initializer holds the thread back until its end.
void MarkCurrentThread(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// Marks the calling thread, one of no app that works for a run that has ended: each app frame ends
// before its first instruction. Nothing kicks it.
void RunNoAppCode(Thread* self) REQUIRES(!Locks::mutator_lock_);

// Whether the calling thread may hold a lock that other apps need: an app frame has a shared object
// locked, or called shared code that called the app again.
bool MayHoldShared(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// Whether klass is of the boot or the system loader: a class that all apps use.
bool IsSharedClass(ObjPtr<mirror::Class> klass) REQUIRES_SHARED(Locks::mutator_lock_);

// Whether the calling thread has kInitializerStack left, or needn't: in another such initializer, while
// it makes a StackOverflowError, and without a reserve.
bool HasInitializerStack(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// Whether the innermost frame of the calling thread runs a method of an app's class.
bool IsAppFrameOnTop(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// Whether an exception ends this frame of the calling thread without a look at its handlers.
bool PopsFrame(Thread* self, const ShadowFrame& frame) REQUIRES_SHARED(Locks::mutator_lock_);

// Releases every monitor the frame holds and keeps the pending exception.
void ReleaseMonitors(Thread* self, ShadowFrame* frame) REQUIRES_SHARED(Locks::mutator_lock_);

// art_fail_stop_helpers' value.
extern std::atomic<int> failing_helpers;

// Puts ThreadDeath in place of a pending exception that says a wait was interrupted, once the calling
// thread has had its time to end by those.
void MayEndInterruption(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// The calling, marked thread has released obj: it looks again if obj held it back. The frame's dex
// pc must be past the monitor-exit; frame_ends for a native method's own monitor.
void MonitorReleased(Thread* self, ObjPtr<mirror::Object> obj, bool frame_ends = false)
    REQUIRES_SHARED(Locks::mutator_lock_);

// The same for the monitors that the end of a method released because its code didn't.
void FrameMonitorsReleased(Thread* self, bool frame_ends = false)
    REQUIRES_SHARED(Locks::mutator_lock_);

// A contended monitor-enter of the interpreter: whether the calling thread gives it up, and the
// begin and the end of its wait. app_frame: in a method of an app's class.
bool LeavesMonitorEnter(Thread* self, bool app_frame);
void WaitsForMonitor(Thread* self, bool app_frame);
void DoneWithMonitor(Thread* self);

// Whether the calling thread, woken in an uninterruptible acquire of sync, a synchronizer of
// java.util.concurrent, gives it up.
bool LeavesAcquire(Thread* self, ObjPtr<mirror::Object> sync) REQUIRES_SHARED(Locks::mutator_lock_);

// The same for an uninterruptible wait that no owner ends; at_once: before the deadline too.
bool LeavesWait(Thread* self, bool at_once);

// The objects whose monitors the frame that visitor is at holds, one entry for each time it entered;
// at a monitor-enter or -exit those before the instruction. Allocates nothing on the heap.
void CollectMonitors(const StackVisitor* visitor, std::vector<mirror::Object*>* monitors)
    REQUIRES_SHARED(Locks::mutator_lock_);

// Drops what the stop keeps for a thread that ends.
void ThreadEnds(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_);

// The initializer of a shared class on the calling thread, from Begin to the end of the scope.
class ScopedSharedInitializer {
 public:
  explicit ScopedSharedInitializer(Thread* self) : self_(self) {}
  ~ScopedSharedInitializer() REQUIRES_SHARED(Locks::mutator_lock_) {
    if (begun_) {
      End();
    }
  }
  void Begin();
  bool HasBegun() const { return begun_; }

 private:
  void End() REQUIRES_SHARED(Locks::mutator_lock_);

  Thread* const self_;
  bool begun_ = false;
};

}  // namespace app_stop
}  // namespace art

#endif  // ART_RUNTIME_APP_STOP_H_
