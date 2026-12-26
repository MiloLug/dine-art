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

/* Ends the run of the app that group is of, for good. From here on Thread.start throws in it, a
 * thread that was just started ends without its run(), joins and JNI attaches to it fail, no code of
 * the app runs to clean up its objects, and its live threads count as stopping. Any attached thread
 * may call it, any number of times. False without -Xone-process and for a group without a tag or a
 * CleanupDomain. */
bool art_stop_app(JNIEnv *env, jobject group);

/* Marks the calling thread as stopping. False without -Xone-process and for a thread without a tag. */
bool art_stop_current_thread(void);

/* Whether the calling thread's run has ended, or the thread has marked itself. */
bool art_thread_is_stopping(void);

/* The number of live threads with this tag, 0 without -Xone-process. visit, if not NULL, then gets
 * each one's name, valid during the call; it may call into the VM. */
size_t art_app_threads(JNIEnv *env, const void *tag, void (*visit)(const char *name, void *data),
                       void *data);

/* The Java_* names the native library (its file's stem: "javacore" for libjavacore.so) may
 * resolve, replacing an earlier list; names are copied. Any time, also before the VM. On Apple,
 * where every library is the app's image, a library without a list resolves none. */
void art_register_jni_symbols(const char *library, const char *const *names, size_t count);

#ifdef __cplusplus
}
#endif

#endif
