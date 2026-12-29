/* SPDX-License-Identifier: MIT */
/* C API for an embedder that runs apps in the VM. A run of an app is a ThreadGroup with a
 * java.lang.ref.CleanupDomain made for it and then an opaque tag in its embedderTag. ART copies the
 * tag to every thread that starts in or attaches to the group or a subgroup; two runs, also of one
 * app, have different tags.
 *
 * Several apps in one VM need the VM option -Xone-process. With it a thread that a run's thread
 * makes in a group without a tag belongs to that run too, and a run can end (art_stop_app). */
#ifndef ART_EMBEDDER_H
#define ART_EMBEDDER_H

#include <stdbool.h>
#include <stddef.h>

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The calling thread's tag, NULL for none or an unattached thread. Async-signal-safe. */
void *art_thread_embedder_tag(void);

/* Moves the calling attached thread into group and takes group's tag. False with the Java
 * exception pending, and nothing moved, when that fails: IllegalThreadStateException for a run that
 * has ended and for a thread that is stopping, which can't leave its run. */
bool art_join_thread_group(JNIEnv *env, jobject group);

/* Threads that attach through JNI without a group join this one instead of the main group. Set
 * once per VM: false, and nothing changes, on a second call and with -Xone-process, where the group
 * would outlive its app. */
bool art_set_default_attach_group(JNIEnv *env, jobject group);

/* What the run of the app that group is of finds as its target SDK, package name and data directory,
 * in ART and through VMRuntime. 0 and NULL: the VM's, which every shared class gets. Before the app's
 * first class is loaded. False without -Xone-process, for a group without a CleanupDomain, and with
 * the Java exception pending when the memory is out; nothing is set then. */
bool art_set_app_info(JNIEnv *env, jobject group, int target_sdk, const char *package,
                      const char *data_dir);

/* Ends the run of the app that group is of, for good. From here on Thread.start throws in it, a
 * thread that was just started ends without its run(), joins and JNI attaches to it fail, and no
 * code of the app runs to clean up its objects. Its live threads unwind out of the app's methods
 * without running a catch or finally of them; shared code on the way sees a ThreadDeath and cleans
 * up as for any exception. A thread that has locked an object other apps can reach goes on until it
 * releases it, for at most five seconds, and one in the initializer of a shared class until that is
 * done. The call returns at once and a thread of ART's own wakes the threads that wait: poll
 * art_app_threads for the end. One that is still there after seven seconds is logged and is left
 * over: native code that doesn't return, an endless initializer.
 * Present limits (MA4): a left-over thread keeps the shared objects and java.util.concurrent locks
 * it has. A thread that ends can take an element with it from a queue that another app uses too. An
 * object that only a chain of more than four references or a weak one connects to a shared class
 * doesn't count as shared, so a thread can end in the middle of a block on it. When shared classes
 * lead to very many objects, an app's own object may count as shared, which holds a thread in a
 * block on it. After a shared method returns, a method of the app goes on until its next call,
 * backward branch or caught exception. An app's @FastNative or @CriticalNative method that a shared
 * method calls still runs. A thread that the app's native code attached without a group belongs to no
 * run: it goes on and isn't counted (:=bug-tracker::ART-96=:).
 * Any attached thread may call it, any number of times. False without -Xone-process and for a group
 * without a tag or a CleanupDomain. */
bool art_stop_app(JNIEnv *env, jobject group);

/* Returns once ART lets the calling attached thread run Java code and the collection of garbage that
 * runs then, if one does, is over; later ones don't count. A thread that can't be paused, as in a
 * @FastNative method that doesn't return, holds up both. Allocates nothing and starts no
 * collection. */
void art_wait_for_gc(JNIEnv *env);

/* Ends the calling thread as art_stop_app ends the threads of a run, but doesn't let locked objects
 * hold it back. It unwinds once the caller has returned to Java. Does not return when the
 * initializer of a shared class is on its stack: record the run's end before the call and hold no
 * lock that others need. False without -Xone-process and for a thread without a tag. */
bool art_stop_current_thread(void);

/* Whether the calling thread is unwinding: native code should return to Java and call no more of it.
 * False while a locked object or an initializer holds the thread back, since calls work then. */
bool art_thread_is_stopping(void);

/* The number of live threads with this tag, those that Thread.start is making included; 0 without
 * -Xone-process. visit, if not NULL, then gets each one's name, valid during the call; it may call
 * into the VM. */
size_t art_app_threads(JNIEnv *env, const void *tag, void (*visit)(const char *name, void *data),
                       void *data);

/* What came of an app's code, for art_app_hooks.failed. */
enum art_app_failure {
  ART_APP_UNCAUGHT,     /* an exception that no handler of the app dealt with */
  ART_APP_TIMED_OUT,    /* a finalizer, or a Cleaner of no app, over its limit of ten seconds */
  ART_APP_SERVICE_LOST, /* a thread that every app needs stands still and has no replacement */
};

/* The ends of Java code. A hook is called on the thread that exits or fails, in native code without a
 * pending exception, and never for a run that art_stop_app has ended. It can come more than once for a
 * run, from several threads at a time. Threads that all apps need may wait for it: return soon.
 *
 * With -Xone-process and on a thread of a run the thread is stopped when the hook returns, as by
 * art_stop_current_thread; ending the rest of the run is the embedder's. Without the option the process
 * ends when it returns, as without a hook. */
struct art_app_hooks {
  /* Runtime.exit (run_hooks) or halt. Exit hooks: Runtime.runShutdownHooks on a thread of the run.
   * handled: the uncaught exception that a handler of the run is dealing with, else NULL.
   * may_wait: false when the caller may hold a lock that other apps need. Not called on a thread of no
   * app with -Xone-process: that gets an IllegalStateException. Runtime.exitVm ends the process on any
   * thread. NULL: every exit ends the process. */
  void (*exit)(JNIEnv *env, int status, bool run_hooks, jthrowable handled, bool may_wait);
  /* thread is the one that failed or hangs, which for a timeout isn't the caller. With -Xone-process and
   * on a thread of no app the VM goes on, but for ART_APP_SERVICE_LOST: that ends the process with 10,
   * always. NULL: the process ends with 10. */
  void (*failed)(JNIEnv *env, enum art_app_failure what, jobject thread, jthrowable exception);
};

/* Before the first app; the struct is copied. */
void art_set_app_hooks(const struct art_app_hooks *hooks);

/* An error that ART finds in what an app does: a JNI call used wrongly, or more than 51200 live
 * global or weak global JNI references of one run. Exits and uncaught exceptions go to art_app_hooks
 * alone. */
enum art_failure { ART_FAILURE_JNI, ART_FAILURE_REFERENCES };

/* summary: one line. details: the message whole, then the thread's Java stack. They and thread, its
 * name, are valid during the call. tag: the run whose thread fails, which ends as by
 * art_stop_current_thread; the embedder ends the run's other threads (art_stop_app). NULL for a
 * thread of no app: it goes on, its failed JNI call gave 0, and it may fail again and again. After
 * the hook the process ends for a call on a thread that isn't attached to the VM, which only CheckJNI
 * finds, and for a thread of no app that would keep a JNI monitor for good. A present limit until
 * :=multi-app::MA4=: frees an ended run's references: about 20 runs that leak up to their limit fill
 * the tables that all share, and that ends the process without the hook.
 * Called on the failing thread, which may hold locks of ART: only record the failure and wake another
 * thread, no call into the VM and no wait. */
typedef void (*art_failure_hook)(enum art_failure kind, void *tag, const char *thread,
                                 const char *summary, const char *details);

/* Once, before the first app. False without -Xone-process: there, as without a hook, such an error
 * ends the process. */
bool art_set_failure_hook(art_failure_hook hook);

/* The Java_* names the native library (its file's stem: "javacore" for libjavacore.so) may
 * resolve, replacing an earlier list; names are copied. Any time, also before the VM. On Apple,
 * where every library is the app's image, a library without a list resolves none. */
void art_register_jni_symbols(const char *library, const char *const *names, size_t count);

#ifdef __cplusplus
}
#endif

#endif
