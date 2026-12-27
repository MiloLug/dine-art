/* SPDX-License-Identifier: MIT */
#include "failures.h"

#include <unistd.h>

#include <atomic>
#include <mutex>
#include <string>
#include <vector>

#include "android-base/logging.h"
#include "art_embedder.h"
#include "embedder.h"

// ART's class, of which libart exports this function.
namespace art {
class JavaVMExt : public JavaVM {
 public:
  bool SetCheckJniEnabled(bool enabled);
};
}  // namespace art

namespace {

std::mutex gFailuresLock;
std::vector<std::string> gFailures;
std::vector<std::string> gErrors;
std::atomic<bool> gHold{false};
std::atomic<int> gInHook{0};

void OnFailure(art_failure kind, void *tag, const char *thread, const char *summary,
               const char *details) {
  {
    std::lock_guard<std::mutex> lock(gFailuresLock);
    for (std::string part : {std::string(kind == ART_FAILURE_JNI ? "jni" : "references"),
                             std::to_string(reinterpret_cast<uintptr_t>(tag)), std::string(thread),
                             std::string(summary), std::string(details)}) {
      gFailures.push_back(part);
    }
  }
  gInHook++;
  while (gHold) usleep(1000);
  gInHook--;
}

jboolean Hook(JNIEnv *, jclass) { return art_set_failure_hook(OnFailure); }
void Hold(JNIEnv *, jclass, jboolean hold) { gHold = hold; }
jint InHook(JNIEnv *, jclass) { return gInHook; }
void SetCheckJni(JNIEnv *, jclass, jboolean enabled) {
  static_cast<art::JavaVMExt *>(gVm)->SetCheckJniEnabled(enabled);
}

void LogErrors(JNIEnv *, jclass) {
  android::base::SetMinimumLogSeverity(android::base::ERROR);
  android::base::SetLogger([](android::base::LogId, android::base::LogSeverity severity,
                              const char *, const char *, unsigned int, const char *message) {
    if (severity >= android::base::FATAL) fprintf(stderr, "%s\n", message);
    std::lock_guard<std::mutex> lock(gFailuresLock);
    gErrors.push_back(message);
  });
}

jobjectArray Take(JNIEnv *env, std::vector<std::string> *from) {
  std::vector<std::string> parts;
  {
    std::lock_guard<std::mutex> lock(gFailuresLock);
    parts.swap(*from);
  }
  jobjectArray array =
      env->NewObjectArray(parts.size(), env->FindClass("java/lang/String"), nullptr);
  for (size_t i = 0; i < parts.size(); i++) {
    jstring part = env->NewStringUTF(parts[i].c_str());
    env->SetObjectArrayElement(array, i, part);
    env->DeleteLocalRef(part);
  }
  return array;
}

jobjectArray TakeParts(JNIEnv *env, jclass) { return Take(env, &gFailures); }
jobjectArray TakeErrors(JNIEnv *env, jclass) { return Take(env, &gErrors); }

const JNINativeMethod kMethods[] = {
    NATIVE("hook", "()Z", Hook),
    NATIVE("hold", "(Z)V", Hold),
    NATIVE("inHook", "()I", InHook),
    NATIVE("setCheckJni", "(Z)V", SetCheckJni),
    NATIVE("takeParts", "()[Ljava/lang/String;", TakeParts),
    NATIVE("logErrors", "()V", LogErrors),
    NATIVE("takeErrors", "()[Ljava/lang/String;", TakeErrors),
};

}  // namespace

bool RegisterFailures(JNIEnv *env) {
  jclass failures = env->FindClass("Failures");
  return failures != nullptr &&
         env->RegisterNatives(failures, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
