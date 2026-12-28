/* SPDX-License-Identifier: MIT */
#include <signal.h>

#include <cstdint>

#include "embedder.h"

namespace {

// The calling thread's signal stack, 0 without one.
jlong SignalStack(JNIEnv *, jclass) {
  stack_t stack;
  if (sigaltstack(nullptr, &stack) != 0 || (stack.ss_flags & SS_DISABLE) != 0) return 0;
  return static_cast<jlong>(reinterpret_cast<uintptr_t>(stack.ss_sp));
}

const JNINativeMethod kMethods[] = {NATIVE("signalStack", "()J", SignalStack)};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
