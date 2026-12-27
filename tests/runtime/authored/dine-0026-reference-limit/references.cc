/* SPDX-License-Identifier: MIT */
// Natives for Refs.
#include <jni.h>

#include <atomic>
#include <cstdint>
#include <thread>
#include <vector>

#include "app_failure_check.h"
#include "art_embedder.h"
#include "embedder.h"
#include "failures.h"

namespace {

jobject AddOne(JNIEnv *env, bool weak, jobject object) {
  return weak ? env->NewWeakGlobalRef(object) : env->NewGlobalRef(object);
}

jlongArray Add(JNIEnv *env, jclass, jboolean weak, jobject object, jint n) {
  std::vector<jlong> refs;
  for (jint i = 0; i < n; i++) refs.push_back(reinterpret_cast<intptr_t>(AddOne(env, weak, object)));
  jlongArray array = env->NewLongArray(n);
  env->SetLongArrayRegion(array, 0, n, refs.data());
  return array;
}

std::atomic<int> gAdded;

jint AddMany(JNIEnv *env, jclass, jboolean weak, jobject object, jint n) {
  int added = 0;
  for (jint i = 0; i < n; i++) added += AddOne(env, weak, object) != nullptr;
  gAdded = added;
  return added;
}
jint LastAdded(JNIEnv *, jclass) { return gAdded; }

void Delete(JNIEnv *env, jclass, jboolean weak, jlongArray array) {
  std::vector<jlong> refs(env->GetArrayLength(array));
  env->GetLongArrayRegion(array, 0, refs.size(), refs.data());
  for (jlong ref : refs) {
    jobject object = reinterpret_cast<jobject>(static_cast<intptr_t>(ref));
    weak ? env->DeleteWeakGlobalRef(object) : env->DeleteGlobalRef(object);
  }
}

// two bits each for the kind and the serial number (indirect_reference_table.h)
jint Index(JNIEnv *, jclass, jlong ref) { return ref >> 4; }
jlong Count(JNIEnv *, jclass, jlong tag, jboolean weak) {
  return art_count_app_references(reinterpret_cast<void *>(static_cast<uintptr_t>(tag)), weak);
}
jboolean Stopping(JNIEnv *, jclass) { return art_thread_is_stopping(); }
jlong Tag(JNIEnv *, jclass) { return reinterpret_cast<uintptr_t>(art_thread_embedder_tag()); }

void NullObject(JNIEnv *env, jclass) { env->GetObjectClass(nullptr); }
// Two releases that release nothing: of no array, and of another array's elements.
void ReleaseWrong(JNIEnv *env, jclass, jintArray array, jintArray other) {
  void *elements = env->GetPrimitiveArrayCritical(array, nullptr);
  env->ReleasePrimitiveArrayCritical(nullptr, elements, 0);
  void *others = env->GetPrimitiveArrayCritical(other, nullptr);
  env->GetPrimitiveArrayCritical(array, nullptr);
  env->ReleasePrimitiveArrayCritical(array, others, 0);
  env->ReleasePrimitiveArrayCritical(other, others, 0);
}
void ExitWrong(JNIEnv *env, jclass, jobject lock) {
  jobject deleted = env->NewGlobalRef(lock);
  env->MonitorEnter(deleted);
  env->DeleteGlobalRef(deleted);
  env->MonitorExit(deleted);
}
void KeepCritical(JNIEnv *env, jclass, jintArray array) { env->GetPrimitiveArrayCritical(array, nullptr); }

void Unattached(JNIEnv *env, jclass cls) {
  cls = static_cast<jclass>(env->NewGlobalRef(cls));
  std::thread([=] { env->GetSuperclass(cls); }).join();
}

const JNINativeMethod kMethods[] = {
    NATIVE("add", "(ZLjava/lang/Object;I)[J", Add),
    NATIVE("addMany", "(ZLjava/lang/Object;I)I", AddMany),
    NATIVE("lastAdded", "()I", LastAdded),
    NATIVE("delete", "(Z[J)V", Delete),
    NATIVE("index", "(J)I", Index),
    NATIVE("count", "(JZ)J", Count),
    NATIVE("stopping", "()Z", Stopping),
    NATIVE("tag", "()J", Tag),
    NATIVE("nullObject", "()V", NullObject),
    NATIVE("keepCritical", "([I)V", KeepCritical),
    NATIVE("releaseWrong", "([I[I)V", ReleaseWrong),
    NATIVE("exitWrong", "(Ljava/lang/Object;)V", ExitWrong),
    NATIVE("unattached", "()V", Unattached),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass) {
  return RegisterFailures(env) &&
         env->RegisterNatives(env->FindClass("Refs"), kMethods,
                              sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
