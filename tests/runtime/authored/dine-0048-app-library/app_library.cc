/* SPDX-License-Identifier: MIT */
// Two loaders open it, and both see the same variables: Main's, which stays, asks what became of the other's.

#include <atomic>
#include <thread>

#include <jni.h>
#include <unistd.h>

static std::atomic<int> unloads, beats;

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM*, void*) { return JNI_VERSION_1_6; }

extern "C" JNIEXPORT void JNI_OnUnload(JavaVM*, void*) { unloads++; }

extern "C" JNIEXPORT void JNICALL Java_Guest_startThread(JNIEnv*, jclass) {
  std::thread([] {
    for (;; beats++) {
      usleep(1000);
    }
  }).detach();
}

extern "C" JNIEXPORT jint JNICALL Java_Main_unloads(JNIEnv*, jclass) { return unloads; }

extern "C" JNIEXPORT jint JNICALL Java_Main_beats(JNIEnv*, jclass) { return beats; }
