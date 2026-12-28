/* SPDX-License-Identifier: MIT */
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "art_embedder.h"
#include "embedder.h"

namespace {

jstring Names(JNIEnv *env, jclass, jlong tag) {
  std::string names;
  art_app_threads(
      env, reinterpret_cast<void *>(static_cast<uintptr_t>(tag)),
      [](const char *name, void *data) { *static_cast<std::string *>(data) += std::string(" ") + name; }, &names);
  return env->NewStringUTF(names.c_str());
}

// Starts the process again, once, with the library before all others.
void Preload(JNIEnv *env, jclass, jstring library) {
  const char *path = env->GetStringUTFChars(library, nullptr);
  const char *preloaded = getenv("LD_PRELOAD");
  if (preloaded != nullptr && strcmp(preloaded, path) == 0) {
    env->ReleaseStringUTFChars(library, path);
    return;
  }
  setenv("LD_PRELOAD", path, 1);
  env->ReleaseStringUTFChars(library, path);
  std::ifstream file("/proc/self/cmdline", std::ios::binary);
  std::string line{std::istreambuf_iterator<char>(file), {}};
  std::vector<char *> args;
  for (size_t at = 0; at < line.size(); at += strlen(&line[at]) + 1) args.push_back(&line[at]);
  args.push_back(nullptr);
  execv("/proc/self/exe", args.data());
  perror("execv");
  _exit(1);
}

const JNINativeMethod kMethods[] = {
    NATIVE("names", "(J)Ljava/lang/String;", Names),
    NATIVE("preload", "(Ljava/lang/String;)V", Preload),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) { return env->RegisterNatives(main, kMethods, 2) == JNI_OK; }
