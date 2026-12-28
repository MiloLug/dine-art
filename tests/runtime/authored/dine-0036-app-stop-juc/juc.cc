/* SPDX-License-Identifier: MIT */
#include <jni.h>
#include <pthread.h>
#include <unistd.h>

#include <atomic>

#include "embedder.h"

namespace {

struct Attached {
  jobject group, body;
};

void *RunBody(void *arg) {
  Attached *attached = static_cast<Attached *>(arg);
  JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("attached"), attached->group};
  JNIEnv *env;
  if (gVm->AttachCurrentThread(&env, &args) != JNI_OK) return nullptr;
  env->CallVoidMethod(attached->body,
                      env->GetMethodID(env->FindClass("java/lang/Runnable"), "run", "()V"));
  env->ExceptionClear();
  gVm->DetachCurrentThread();
  return nullptr;
}

// Runs body on a thread that Java didn't start.
void Attach(JNIEnv *env, jclass, jobject group, jobject body) {
  pthread_t thread;
  pthread_create(&thread, nullptr, RunBody,
                 new Attached{env->NewGlobalRef(group), env->NewGlobalRef(body)});
  pthread_detach(thread);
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

const JNINativeMethod kMethods[] = {
    NATIVE("attach", "(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;)V", Attach),
    NATIVE("stayRunnable", "()V", StayRunnable),
    NATIVE("isRunnable", "()Z", IsRunnable),
    NATIVE("begun", "()I", Begun),
    NATIVE("leaveRunnable", "()V", LeaveRunnable),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
