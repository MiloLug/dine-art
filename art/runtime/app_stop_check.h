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

#ifdef __cplusplus
}
#endif

#endif
