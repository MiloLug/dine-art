/* SPDX-License-Identifier: MIT */
#include "embedder.h"
#include "hooks.h"

bool RegisterCases(JNIEnv *env, jclass) { return RegisterHooks(env); }
