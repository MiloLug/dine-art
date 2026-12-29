/* SPDX-License-Identifier: MIT */
/* For the tests of app_stop.h alone, and so not in art_embedder.h: a binary that links ART
 * statically and doesn't call it leaves its object file out. */
#ifndef ART_RUNTIME_APP_STOP_CHECK_H_
#define ART_RUNTIME_APP_STOP_CHECK_H_

#include <stddef.h>

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Monitors that no live thread will release: the owner has ended, or no frame and no JNI
 * MonitorEnter of it has locked the object. Suspends all threads. */
size_t art_count_ownerless_monitors(JNIEnv *env);

/* What fails of the threads that the stop makes for a thread in a channel or selector operation:
 * 0 nothing, 1 the pthread, 2 its attach. A release build keeps the stop's two reads of the value:
 * the library is the same for both builds, and only a thread in such an operation comes to them. */
void art_fail_stop_helpers(int what);

#ifdef __cplusplus
}
#endif

#endif
