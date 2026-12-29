/* SPDX-License-Identifier: MIT */
// Natives for Main and Apps.

#include <jni.h>
#include <pthread.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <thread>
#include <vector>

#include "app_stop_check.h"
#include "art_embedder.h"
#include "embedder.h"

namespace {

void EnterNative(JNIEnv *env, jclass, jobject lock) {
  env->MonitorEnter(lock);
  env->MonitorExit(lock);
}
// The app's code runs in the callback, under a monitor that no frame of its own has.
void HoldNative(JNIEnv *env, jclass apps, jobject lock, jobject probe, jboolean exits) {
  env->MonitorEnter(lock);
  env->CallStaticVoidMethod(apps, env->GetStaticMethodID(apps, "turnUntilGo", "(LProbe;)V"), probe);
  if (exits) env->MonitorExit(lock);  // else CheckJNI does
}
// In a synchronized method of an object that others can reach.
void LeaveNative(JNIEnv *env, jobject, jclass apps, jobject lock, jobject probe) {
  HoldNative(env, apps, lock, probe, /*exits=*/JNI_FALSE);
}
void SyncNative(JNIEnv *, jclass) {}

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
std::atomic<int> gBegun{0};

// Longer than any timeout of the stop's.
void StayRunnable(JNIEnv *, jclass) {
  gRunnable = true;
  gBegun++;
  for (int i = 0; i < 20'000 && !gLeave; i++) usleep(1000);
  gRunnable = false;
}
jboolean IsRunnable(JNIEnv *, jclass) { return gRunnable; }
jint Begun(JNIEnv *, jclass) { return gBegun; }
void LeaveRunnable(JNIEnv *, jclass) { gLeave = true; }

void ThrowOne(JNIEnv *env, jobject) {
  env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "thrown by the native");
}

void UntilGo(JNIEnv *env, jobject, jobject probe) {
  AddReady(env, probe);
  jfieldID go = env->GetFieldID(env->GetObjectClass(probe), "go", "Z");
  while (!env->GetBooleanField(probe, go)) usleep(1000);
}

void SetNatives(JNIEnv *env, jclass, jclass apps, jclass held_by_native,
                jclass left_by_synchronized) {
  const JNINativeMethod methods[] = {
      NATIVE("enterNative", "(Ljava/lang/Object;)V", EnterNative),
      NATIVE("holdNative", "(Ljava/lang/Object;LProbe;Z)V", HoldNative),
      NATIVE("syncNative", "()V", SyncNative),
      NATIVE("attachAndCall", "(Ljava/lang/ThreadGroup;LProbe;)V", AttachAndCall),
      NATIVE("stayRunnable", "()V", StayRunnable),
  };
  env->RegisterNatives(apps, methods, sizeof(methods) / sizeof(methods[0]));
  const JNINativeMethod held[] = {NATIVE("untilGo", "(LProbe;)V", UntilGo),
                                  NATIVE("throwOne", "()V", ThrowOne)};
  env->RegisterNatives(held_by_native, held, 2);
  const JNINativeMethod leave =
      NATIVE("leaveNative", "(Ljava/lang/Class;Ljava/lang/Object;LProbe;)V", LeaveNative);
  env->RegisterNatives(left_by_synchronized, &leave, 1);
}

void FailHelpers(JNIEnv *, jclass, jint what) { art_fail_stop_helpers(what); }

const JNINativeMethod kMethods[] = {
    NATIVE("failHelpers", "(I)V", FailHelpers),
    NATIVE("attachRace", "(Ljava/lang/ThreadGroup;I)I", AttachRace),
    NATIVE("isRunnable", "()Z", IsRunnable),
    NATIVE("begun", "()I", Begun),
    NATIVE("leaveRunnable", "()V", LeaveRunnable),
    NATIVE("setNatives", "(Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/Class;)V", SetNatives),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
