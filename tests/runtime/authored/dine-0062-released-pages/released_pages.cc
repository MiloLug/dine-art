/* SPDX-License-Identifier: MIT */
#include <jni.h>

#ifdef __APPLE__
#include <mach/mach.h>
#else
#include <cstdio>
#endif

namespace {

// Bytes of memory the process has, with what is compressed or swapped out; -1 on an error.
jlong Footprint(JNIEnv *, jclass) {
#ifdef __APPLE__
  task_vm_info_data_t info;
  mach_msg_type_number_t count = TASK_VM_INFO_COUNT;
  if (task_info(mach_task_self(), TASK_VM_INFO, reinterpret_cast<task_info_t>(&info), &count) != KERN_SUCCESS) {
    return -1;
  }
  return info.phys_footprint;
#else
  FILE *status = fopen("/proc/self/status", "r");
  if (status == nullptr) return -1;
  char line[256];
  long long total = 0, kb;
  int found = 0;
  while (fgets(line, sizeof(line), status) != nullptr) {
    if (sscanf(line, "VmRSS: %lld", &kb) == 1 || sscanf(line, "VmSwap: %lld", &kb) == 1) {
      total += kb << 10;
      found++;
    }
  }
  fclose(status);
  return found == 2 ? total : -1;
#endif
}

const JNINativeMethod kMethods[] = {
    {const_cast<char *>("footprint"), const_cast<char *>("()J"), reinterpret_cast<void *>(Footprint)},
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass main = env->FindClass("Main");
  if (main == nullptr || env->RegisterNatives(main, kMethods, 1) != JNI_OK) return JNI_ERR;
  return JNI_VERSION_1_6;
}
