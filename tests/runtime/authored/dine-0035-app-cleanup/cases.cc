/* SPDX-License-Identifier: MIT */
#include <sys/resource.h>
#include <unistd.h>

#include <atomic>

#include "embedder.h"
#include "hooks.h"

namespace {

std::atomic<int> gRan{0};

void Ran(JNIEnv *, jobject) { gRan++; }
jobject Makes(JNIEnv *env, jobject) {
  gRan++;
  return env->NewStringUTF("made");
}
void Stack(JNIEnv *, jobject, jlong, jlong, jlong, jlong, jlong, jlong, jlong, jlong, jlong, jdouble,
           jdouble, jdouble, jdouble, jdouble, jdouble, jdouble, jdouble, jdouble, jobject) {
  gRan++;
}
// Nothing gets a thread out of it.
void Sleep(JNIEnv *, jobject) {
  for (int i = 0; i < 60; i++) sleep(1);
}

const JNINativeMethod kNatives[] = {
    NATIVE("locked", "()V", Ran),
    NATIVE("plain", "()V", Ran),
    NATIVE("makes", "()Ljava/lang/Object;", Makes),
    NATIVE("stack", "(JJJJJJJJJDDDDDDDDDLjava/lang/Object;)V", Stack),
};
const JNINativeMethod kFinalize[] = {NATIVE("finalize", "()V", Ran)};
const JNINativeMethod kSleep[] = {NATIVE("sleep", "()V", Sleep)};

void Bind(JNIEnv *env, jclass, jclass natives, jclass finalizer, jclass sleeper) {
  env->RegisterNatives(natives, kNatives, sizeof(kNatives) / sizeof(kNatives[0]));
  env->RegisterNatives(finalizer, kFinalize, 1);
  env->RegisterNatives(sleeper, kSleep, 1);
}

jint NativesRan(JNIEnv *, jclass) { return gRan; }

jboolean LimitThreads(JNIEnv *, jclass, jboolean to_these) {
  rlimit limit;
  getrlimit(RLIMIT_NPROC, &limit);
  limit.rlim_cur = to_these ? 1 : limit.rlim_max;
  return setrlimit(RLIMIT_NPROC, &limit) == 0;
}

const JNINativeMethod kMethods[] = {
    NATIVE("bind", "(Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/Class;)V", Bind),
    NATIVE("nativesRan", "()I", NativesRan),
    NATIVE("limitThreads", "(Z)Z", LimitThreads),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return RegisterHooks(env) &&
         env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
