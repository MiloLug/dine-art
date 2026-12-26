/* SPDX-License-Identifier: MIT */
// Natives for Embedder. RegisterNatives keeps Java_* symbols out of a shared binary.
#include "embedder.h"

#include <sys/resource.h>

#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "android-base/logging.h"
#include "app_stop_check.h"
#include "art_embedder.h"

JavaVM *gVm;

namespace {

std::mutex gLock;
std::vector<std::string> gLines;

void *ToTag(jlong tag) { return reinterpret_cast<void *>(static_cast<uintptr_t>(tag)); }

void SetTag(JNIEnv *env, jclass, jobject group, jlong tag) {
  jclass cls = env->FindClass("java/lang/ThreadGroup");
  env->SetLongField(group, env->GetFieldID(cls, "embedderTag", "J"), tag);
}

jboolean Stop(JNIEnv *env, jclass, jobject group) { return art_stop_app(env, group); }
jboolean StopCurrent(JNIEnv *, jclass) { return art_stop_current_thread(); }
jint Threads(JNIEnv *env, jclass, jlong tag) {
  return art_app_threads(env, ToTag(tag), nullptr, nullptr);
}
jint OwnerlessMonitors(JNIEnv *env, jclass) { return art_count_ownerless_monitors(env); }

jlong CpuMillis(JNIEnv *, jclass) {
  rusage usage;
  getrusage(RUSAGE_SELF, &usage);
  return (usage.ru_utime.tv_sec + usage.ru_stime.tv_sec) * 1000 +
         (usage.ru_utime.tv_usec + usage.ru_stime.tv_usec) / 1000;
}

jobjectArray Log(JNIEnv *env, jclass) {
  std::vector<std::string> lines;
  {
    std::lock_guard<std::mutex> lock(gLock);
    lines = gLines;
  }
  jobjectArray array =
      env->NewObjectArray(lines.size(), env->FindClass("java/lang/String"), nullptr);
  for (size_t i = 0; i < lines.size(); i++) {
    jstring line = env->NewStringUTF(lines[i].c_str());
    env->SetObjectArrayElement(array, i, line);
    env->DeleteLocalRef(line);
  }
  return array;
}

const JNINativeMethod kMethods[] = {
    NATIVE("setTag", "(Ljava/lang/ThreadGroup;J)V", SetTag),
    NATIVE("stop", "(Ljava/lang/ThreadGroup;)Z", Stop),
    NATIVE("stopCurrent", "()Z", StopCurrent),
    NATIVE("threads", "(J)I", Threads),
    NATIVE("ownerlessMonitors", "()I", OwnerlessMonitors),
    NATIVE("cpuMillis", "()J", CpuMillis),
    NATIVE("log", "()[Ljava/lang/String;", Log),
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  gVm = vm;
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass embedder = env->FindClass("Embedder");
  if (embedder == nullptr ||
      env->RegisterNatives(embedder, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
  jclass main = env->FindClass("Main");
  if (main == nullptr || !RegisterCases(env, main)) return JNI_ERR;
  android::base::SetLogger([](android::base::LogId, android::base::LogSeverity severity,
                              const char *, const char *, unsigned int, const char *message) {
    if (severity >= android::base::FATAL) fprintf(stderr, "%s\n", message);
    if (strncmp(message, "stop: ", 6) != 0) return;
    if (getenv("STOP_LOG") != nullptr) fprintf(stderr, "%s\n", message);
    std::lock_guard<std::mutex> lock(gLock);
    gLines.push_back(message);
  });
  return JNI_VERSION_1_6;
}
