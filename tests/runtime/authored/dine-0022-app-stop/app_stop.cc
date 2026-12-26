/* SPDX-License-Identifier: MIT */
// Natives for Main and Apps. RegisterNatives keeps Java_* symbols out of a shared binary.

#include <jni.h>
#include <pthread.h>
#include <sys/resource.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "android-base/logging.h"
#include "app_stop_check.h"
#include "art_embedder.h"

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

void EnterNative(JNIEnv *env, jclass, jobject lock) {
  env->MonitorEnter(lock);
  env->MonitorExit(lock);
}
void SyncNative(JNIEnv *, jclass) {}

JavaVM *gVm;

struct Attached {
  jobject group;
  jclass apps;
  jobject probe;
};

void AddReady(JNIEnv *env, jobject probe) {
  jclass cls = env->GetObjectClass(probe);
  jobject ready = env->GetObjectField(
      probe, env->GetFieldID(cls, "ready", "Ljava/util/concurrent/atomic/AtomicInteger;"));
  env->CallIntMethod(ready, env->GetMethodID(env->GetObjectClass(ready), "incrementAndGet", "()I"));
}

void *CallInALoop(void *arg) {
  Attached *attached = static_cast<Attached *>(arg);
  JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("attached"), attached->group};
  JNIEnv *env;
  if (gVm->AttachCurrentThread(&env, &args) != JNI_OK) return nullptr;
  jmethodID called = env->GetStaticMethodID(attached->apps, "called", "()V");
  while (!env->ExceptionCheck()) {
    env->PushLocalFrame(8);
    AddReady(env, attached->probe);
    env->PopLocalFrame(nullptr);
    env->CallStaticVoidMethod(attached->apps, called);
  }
  env->ExceptionClear();
  gVm->DetachCurrentThread();
  return nullptr;
}

void AttachAndCall(JNIEnv *env, jclass apps, jobject group, jobject probe) {
  jobject loader = env->CallObjectMethod(
      apps, env->GetMethodID(env->GetObjectClass(apps), "getClassLoader",
                             "()Ljava/lang/ClassLoader;"));
  jclass calls = static_cast<jclass>(env->CallObjectMethod(
      loader, env->GetMethodID(env->GetObjectClass(loader), "loadClass",
                               "(Ljava/lang/String;)Ljava/lang/Class;"),
      env->NewStringUTF("Apps$AttachedCalls")));
  Attached *attached = new Attached{env->NewGlobalRef(group),
                                    static_cast<jclass>(env->NewGlobalRef(calls)),
                                    env->NewGlobalRef(probe)};
  pthread_t thread;
  pthread_create(&thread, nullptr, CallInALoop, attached);
  pthread_detach(thread);
}

// Stops the run of group while threads attach to it: how many are in it and don't know that it ended.
jint AttachRace(JNIEnv *env, jclass, jobject group, jint delay_ns) {
  jobject shared_group = env->NewGlobalRef(group);
  std::atomic<int> here{0}, unmarked{0};
  std::atomic<bool> go{false}, stopped{false};
  std::vector<std::thread> threads;
  for (int i = 0; i < 4; i++) {
    threads.emplace_back([&] {
      here++;
      while (!go) {}
      JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("races"), shared_group};
      JNIEnv *its_env;
      if (gVm->AttachCurrentThread(&its_env, &args) != JNI_OK) return;
      while (!stopped) usleep(10);
      if (!art_thread_is_stopping()) unmarked++;
      gVm->DetachCurrentThread();
    });
  }
  while (here < 4) {}
  go = true;
  const auto start = std::chrono::steady_clock::now();
  while (std::chrono::steady_clock::now() - start < std::chrono::nanoseconds(delay_ns)) {}
  art_stop_app(env, group);
  stopped = true;
  for (std::thread &thread : threads) thread.join();
  env->DeleteGlobalRef(shared_group);
  return unmarked;
}

std::atomic<bool> gRunnable{false}, gLeave{false};

// Longer than any timeout of the stop's.
void StayRunnable(JNIEnv *, jclass) {
  gRunnable = true;
  for (int i = 0; i < 20'000 && !gLeave; i++) usleep(1000);
}
jboolean IsRunnable(JNIEnv *, jclass) { return gRunnable; }
void LeaveRunnable(JNIEnv *, jclass) { gLeave = true; }

void ThrowOne(JNIEnv *env, jobject) {
  env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "thrown by the native");
}

#define NATIVE(name, signature, function) \
  {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

void UntilGo(JNIEnv *env, jobject, jobject probe) {
  AddReady(env, probe);
  jfieldID go = env->GetFieldID(env->GetObjectClass(probe), "go", "Z");
  while (!env->GetBooleanField(probe, go)) usleep(1000);
}

void SetNatives(JNIEnv *env, jclass, jclass apps, jclass held_by_native) {
  const JNINativeMethod methods[] = {
      NATIVE("enterNative", "(Ljava/lang/Object;)V", EnterNative),
      NATIVE("syncNative", "()V", SyncNative),
      NATIVE("attachAndCall", "(Ljava/lang/ThreadGroup;LProbe;)V", AttachAndCall),
      NATIVE("stayRunnable", "()V", StayRunnable),
  };
  env->RegisterNatives(apps, methods, sizeof(methods) / sizeof(methods[0]));
  const JNINativeMethod held[] = {NATIVE("untilGo", "(LProbe;)V", UntilGo),
                                  NATIVE("throwOne", "()V", ThrowOne)};
  env->RegisterNatives(held_by_native, held, 2);
}

const JNINativeMethod kMethods[] = {
    NATIVE("setTag", "(Ljava/lang/ThreadGroup;J)V", SetTag),
    NATIVE("stop", "(Ljava/lang/ThreadGroup;)Z", Stop),
    NATIVE("stopCurrent", "()Z", StopCurrent),
    NATIVE("threads", "(J)I", Threads),
    NATIVE("attachRace", "(Ljava/lang/ThreadGroup;I)I", AttachRace),
    NATIVE("isRunnable", "()Z", IsRunnable),
    NATIVE("leaveRunnable", "()V", LeaveRunnable),
    NATIVE("ownerlessMonitors", "()I", OwnerlessMonitors),
    NATIVE("cpuMillis", "()J", CpuMillis),
    NATIVE("log", "()[Ljava/lang/String;", Log),
    NATIVE("setNatives", "(Ljava/lang/Class;Ljava/lang/Class;)V", SetNatives),
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  gVm = vm;
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass main = env->FindClass("Main");
  if (main == nullptr) return JNI_ERR;
  if (env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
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
