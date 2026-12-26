/* SPDX-License-Identifier: MIT */
#pragma once

#include <jni.h>

#define NATIVE(name, signature, function) \
  {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

extern JavaVM *gVm;

// The test's own natives, for its class Main.
bool RegisterCases(JNIEnv *env, jclass main);
