/* SPDX-License-Identifier: MIT */
// Natives of dine-0047-daemons-at-exit.
#include "embedder.h"

#include <unistd.h>

#include <atomic>
#include <cstdlib>

static std::atomic<bool> gEnding;

// Keeps the process while the daemons wake. It runs when the library is closed or in exit().
static void WhileItEnds() {
  gEnding = true;
  usleep(2'200'000);
}

static void KeepsProcess(JNIEnv *, jclass) {
  atexit(&WhileItEnds);
}

static void ReturnsAtEnd(JNIEnv *, jclass) {
  while (!gEnding) usleep(1000);
}

static void NeverReturns(JNIEnv *, jclass) {
  for (;;) pause();
}

bool RegisterCases(JNIEnv *env, jclass main) {
  const JNINativeMethod methods[] = {
      NATIVE("keepsProcess", "()V", KeepsProcess),
      NATIVE("returnsAtEnd", "()V", ReturnsAtEnd),
      NATIVE("neverReturns", "()V", NeverReturns),
  };
  return env->RegisterNatives(main, methods, sizeof(methods) / sizeof(methods[0])) == JNI_OK;
}
