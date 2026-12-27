/* SPDX-License-Identifier: MIT */
#include <jni.h>
#include <sys/resource.h>
#include <unistd.h>

#include <atomic>
#include <cstring>

#include "android-base/logging.h"
#include "app_stop_check.h"
#include "art_embedder.h"

#define NATIVE(name, signature, function) \
  {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

namespace {

// Past ART's limit: 1 s in `run`, its 10 s in Dine.
#ifdef __APPLE__
constexpr int kSeconds = 13;
#else
constexpr int kSeconds = 3;
#endif

std::atomic<bool> gStays{false};
std::atomic<int> gBegun{0}, gStackTimeouts{0}, gPauseTimeouts{0};

void StayRunnable(JNIEnv *, jclass) {
  gStays = true;
  gBegun++;
  for (int i = 0; i < kSeconds * 100; i++) usleep(10'000);
  gStays = false;
}
jint Begun(JNIEnv *, jclass) { return gBegun; }
jboolean Stays(JNIEnv *, jclass) { return gStays; }
void Pause(JNIEnv *env, jclass) { art_count_ownerless_monitors(env); }
void WaitForGc(JNIEnv *env, jclass) { art_wait_for_gc(env); }
jint StackTimeouts(JNIEnv *, jclass) { return gStackTimeouts; }
jint PauseTimeouts(JNIEnv *, jclass) { return gPauseTimeouts; }

jlong CpuMillis(JNIEnv *, jclass) {
  rusage usage;
  getrusage(RUSAGE_SELF, &usage);
  return (usage.ru_utime.tv_sec + usage.ru_stime.tv_sec) * 1000 +
         (usage.ru_utime.tv_usec + usage.ru_stime.tv_usec) / 1000;
}

const JNINativeMethod kMethods[] = {
    NATIVE("stayRunnable", "()V", StayRunnable),
    NATIVE("begun", "()I", Begun),
    NATIVE("stays", "()Z", Stays),
    NATIVE("pause", "()V", Pause),
    NATIVE("waitForGc", "()V", WaitForGc),
    NATIVE("stackTimeouts", "()I", StackTimeouts),
    NATIVE("pauseTimeouts", "()I", PauseTimeouts),
    NATIVE("cpuMillis", "()J", CpuMillis),
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass main = env->FindClass("Main");
  if (main == nullptr ||
      env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
  android::base::SetMinimumLogSeverity(android::base::WARNING);
  android::base::SetLogger([](android::base::LogId, android::base::LogSeverity severity,
                              const char *, const char *, unsigned int, const char *message) {
    if (severity >= android::base::FATAL) fprintf(stderr, "%s\n", message);
    if (strstr(message, "stays runnable") == nullptr) return;
    if (strstr(message, "Thread suspension timed out") != nullptr) gStackTimeouts++;
    if (strstr(message, "Thread not suspended") != nullptr) gPauseTimeouts++;
  });
  return JNI_VERSION_1_6;
}
