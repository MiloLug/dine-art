/* SPDX-License-Identifier: MIT */
#include "art_embedder.h"

#include "embedder.h"

namespace {

jboolean SetInfo(JNIEnv *env, jclass, jobject group, jint target, jstring package, jstring dir) {
  const char *name = package == nullptr ? nullptr : env->GetStringUTFChars(package, nullptr);
  const char *data = dir == nullptr ? nullptr : env->GetStringUTFChars(dir, nullptr);
  jboolean set = art_set_app_info(env, group, target, name, data);
  if (name != nullptr) env->ReleaseStringUTFChars(package, name);
  if (data != nullptr) env->ReleaseStringUTFChars(dir, data);
  return set;
}

const JNINativeMethod kMethods[] = {
    NATIVE("setInfo", "(Ljava/lang/ThreadGroup;ILjava/lang/String;Ljava/lang/String;)Z", SetInfo),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, 1) == JNI_OK;
}
