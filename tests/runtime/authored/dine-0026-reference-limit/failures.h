/* SPDX-License-Identifier: MIT */
#pragma once

#include <jni.h>

// Registers the natives of the class Failures: a failure hook (art_embedder.h) that records.
bool RegisterFailures(JNIEnv *env);
