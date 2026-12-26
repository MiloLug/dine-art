/* SPDX-License-Identifier: MIT */
// Natives for Main. RegisterNatives keeps Java_* symbols out of a shared binary.

#include <jni.h>

#include <cstdint>

#include "app_stop_check.h"
#include "art_embedder.h"

namespace {

void *ToTag(jlong tag) { return reinterpret_cast<void *>(static_cast<uintptr_t>(tag)); }

void SetTag(JNIEnv *env, jclass, jobject group, jlong tag) {
  jclass cls = env->FindClass("java/lang/ThreadGroup");
  env->SetLongField(group, env->GetFieldID(cls, "embedderTag", "J"), tag);
}

jboolean Stop(JNIEnv *env, jclass, jobject group) { return art_stop_app(env, group); }
jint Threads(JNIEnv *env, jclass, jlong tag) {
  return art_app_threads(env, ToTag(tag), nullptr, nullptr);
}
jint OwnerlessMonitors(JNIEnv *env, jclass) { return art_count_ownerless_monitors(env); }

#define NATIVE(name, signature, function) \
  {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

const JNINativeMethod kMethods[] = {
    NATIVE("setTag", "(Ljava/lang/ThreadGroup;J)V", SetTag),
    NATIVE("stop", "(Ljava/lang/ThreadGroup;)Z", Stop),
    NATIVE("threads", "(J)I", Threads),
    NATIVE("ownerlessMonitors", "()I", OwnerlessMonitors),
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass main = env->FindClass("Main");
  if (main == nullptr) return JNI_ERR;
  if (env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}
