/* SPDX-License-Identifier: MIT */
#include <pthread.h>

#include <cstdint>

#include "embedder.h"

namespace {

// The end of the calling thread's stack, for the size the system gives it.
uintptr_t StackEnd() {
#if defined(__APPLE__)
  return reinterpret_cast<uintptr_t>(pthread_get_stackaddr_np(pthread_self())) -
         pthread_get_stacksize_np(pthread_self());
#else
  static thread_local uintptr_t end = 0;
  if (end == 0) {
    pthread_attr_t attr;
    void *base;
    size_t size, guard;
    pthread_getattr_np(pthread_self(), &attr);
    pthread_attr_getstack(&attr, &base, &size);
    pthread_attr_getguardsize(&attr, &guard);
    pthread_attr_destroy(&attr);
    end = reinterpret_cast<uintptr_t>(base) + guard;
  }
  return end;
#endif
}

uintptr_t Here() { return reinterpret_cast<uintptr_t>(__builtin_frame_address(0)); }

jint Left(JNIEnv *, jclass) { return static_cast<jint>(Here() - StackEnd()); }

bool HasField(JNIEnv *env, jclass of) { return env->GetStaticFieldID(of, "value", "I") != nullptr; }

jint entered = 0;

// The first thing it does with the class is a lookup, which initializes it.
jboolean Lookup(JNIEnv *env, jclass, jclass of) {
  entered++;
  return HasField(env, of);
}

jint Entered(JNIEnv *, jclass) { return entered; }

__attribute__((noinline)) bool Deeper(JNIEnv *env, jclass of, uintptr_t left) {
  volatile char used[1024];
  used[0] = 0;
  bool found = Here() - StackEnd() > left ? Deeper(env, of, left) : env->AllocObject(of) != nullptr;
  used[1] = used[0];
  return found;
}

// Whether native code can make an object when it has left that much of the stack.
jboolean LookupWith(JNIEnv *env, jclass, jclass of, jint left) { return Deeper(env, of, left); }

struct Small {
  jobject group;
  jclass of;
  bool found;
};

void *RunSmall(void *arg) {
  Small *small = static_cast<Small *>(arg);
  JavaVMAttachArgs args = {JNI_VERSION_1_6, "small", small->group};
  JNIEnv *env;
  if (gVm->AttachCurrentThread(&env, &args) != JNI_OK) return nullptr;
  small->found = HasField(env, small->of);
  gVm->DetachCurrentThread();
  return nullptr;
}

// The same on a thread of its own in the group, with a stack of that size.
jboolean LookupOnSmall(JNIEnv *env, jclass, jobject group, jclass of, jint size) {
  Small small = {env->NewGlobalRef(group), static_cast<jclass>(env->NewGlobalRef(of)), false};
  pthread_attr_t attr;
  pthread_attr_init(&attr);
  pthread_attr_setstacksize(&attr, size);
  pthread_t thread;
  if (pthread_create(&thread, &attr, RunSmall, &small) == 0) pthread_join(thread, nullptr);
  pthread_attr_destroy(&attr);
  env->DeleteGlobalRef(small.group);
  env->DeleteGlobalRef(small.of);
  return small.found;
}

const JNINativeMethod kMethods[] = {
    NATIVE("left", "()I", Left),
    NATIVE("lookup", "(Ljava/lang/Class;)Z", Lookup),
    NATIVE("entered", "()I", Entered),
    NATIVE("lookupWith", "(Ljava/lang/Class;I)Z", LookupWith),
    NATIVE("lookupOnSmall", "(Ljava/lang/ThreadGroup;Ljava/lang/Class;I)Z", LookupOnSmall),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
