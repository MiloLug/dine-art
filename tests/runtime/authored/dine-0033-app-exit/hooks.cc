/* SPDX-License-Identifier: MIT */
// The hooks of art_set_app_hooks: they keep what they were called with, for Hooks.java. They allocate
// nothing in Java's heap, which may be full.
#include "hooks.h"

#include <unistd.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <vector>

#include "art_embedder.h"
#include "embedder.h"

namespace {

struct Call {
  bool exit, run_hooks, may_wait;
  int status;              // or the art_app_failure
  jobject thread, thrown;  // global references
  jobject caller;
  void *tag;
};

std::mutex gLock;
std::vector<Call> gCalls;
jclass gThread, gOutOfMemory;
jmethodID gCurrent;
std::atomic<bool> gEcho{false}, gThrows{false};
std::atomic<bool> gBlocks{false};
std::atomic<jobject> gStops{nullptr};
jclass gHooks;

void Keep(JNIEnv *env, Call call) {
  call.caller = env->NewGlobalRef(env->CallStaticObjectMethod(gThread, gCurrent));
  call.tag = art_thread_embedder_tag();
  std::lock_guard<std::mutex> lock(gLock);
  gCalls.push_back(call);
}

void Act(JNIEnv *env) {
  if (jobject group = gStops.exchange(nullptr)) {
    art_stop_app(env, group);
    env->DeleteGlobalRef(group);
  }
  if (gBlocks.exchange(false)) {
    env->CallStaticVoidMethod(gHooks, env->GetStaticMethodID(gHooks, "read", "()V"));
    env->ExceptionClear();
  }
  if (gThrows.exchange(false)) env->ThrowNew(env->FindClass("java/lang/Error"), "of the hook");
}

const char *Thrown(JNIEnv *env, jthrowable thrown) {
  if (thrown == nullptr) return "nothing";
  return env->IsInstanceOf(thrown, gOutOfMemory) ? "OutOfMemoryError" : "a throwable";
}

void Say(const char *line, int length) {
  if (write(STDOUT_FILENO, line, length) != length) _exit(99);
}

void OnExit(JNIEnv *env, int status, bool run_hooks, jthrowable handled, bool may_wait) {
  if (gEcho) {
    char line[100];
    Say(line, snprintf(line, sizeof(line), "hook: %s(%d), handled %s%s\n",
                       run_hooks ? "exit" : "halt", status, Thrown(env, handled),
                       may_wait ? "" : ", MAY NOT WAIT"));
    return;
  }
  Keep(env, {true, run_hooks, may_wait, status, nullptr, env->NewGlobalRef(handled)});
  Act(env);
}

void OnFailed(JNIEnv *env, art_app_failure what, jobject thread, jthrowable exception) {
  if (gEcho) {
    const char *const kinds[] = {"uncaught", "timed out", "service lost"};
    char line[100];
    Say(line, snprintf(line, sizeof(line), "hook: %s %s%s\n", kinds[what], Thrown(env, exception),
                       thread == nullptr ? ", NO THREAD" : ""));
    return;
  }
  Keep(env, {false, false, false, what, env->NewGlobalRef(thread), env->NewGlobalRef(exception)});
  Act(env);
}

void Set(JNIEnv *, jclass, jboolean exit, jboolean failed, jboolean echo) {
  gEcho = echo;
  art_app_hooks hooks{exit ? OnExit : nullptr, failed ? OnFailed : nullptr};
  art_set_app_hooks(&hooks);
}

// refs gets the throwable, failed's thread and the caller; back come exit, status or kind, run_hooks,
// may_wait and the caller's tag.
jlongArray Take(JNIEnv *env, jclass, jobjectArray refs) {
  Call call;
  {
    std::lock_guard<std::mutex> lock(gLock);
    if (gCalls.empty()) return nullptr;
    call = gCalls.front();
    gCalls.erase(gCalls.begin());
  }
  jobject objects[] = {call.thrown, call.thread, call.caller};
  for (int i = 0; i < 3; i++) {
    env->SetObjectArrayElement(refs, i, objects[i]);
    if (objects[i] != nullptr) env->DeleteGlobalRef(objects[i]);
  }
  const jlong values[] = {call.exit, call.status, call.run_hooks, call.may_wait,
                          static_cast<jlong>(reinterpret_cast<uintptr_t>(call.tag))};
  jlongArray array = env->NewLongArray(5);
  env->SetLongArrayRegion(array, 0, 5, values);
  return array;
}

void Stops(JNIEnv *env, jclass, jobject group, jboolean reads) {
  gStops = env->NewGlobalRef(group);
  gBlocks = reads;
}

void Throws(JNIEnv *, jclass) { gThrows = true; }

const JNINativeMethod kMethods[] = {
    NATIVE("set", "(ZZZ)V", Set),
    NATIVE("take", "([Ljava/lang/Object;)[J", Take),
    NATIVE("nextStops", "(Ljava/lang/ThreadGroup;Z)V", Stops),
    NATIVE("nextThrows", "()V", Throws),
};

}  // namespace

bool RegisterHooks(JNIEnv *env) {
  gThread = static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/Thread")));
  gOutOfMemory =
      static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/OutOfMemoryError")));
  gCurrent = env->GetStaticMethodID(gThread, "currentThread", "()Ljava/lang/Thread;");
  jclass hooks = env->FindClass("Hooks");
  if (hooks == nullptr) return false;
  gHooks = static_cast<jclass>(env->NewGlobalRef(hooks));
  return env->RegisterNatives(gHooks, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
