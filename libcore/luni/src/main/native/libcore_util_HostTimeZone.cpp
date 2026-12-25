// SPDX-License-Identifier: MIT
#include <limits.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <nativehelper/JNIHelp.h>
#include <nativehelper/ScopedUtfChars.h>
#include <nativehelper/jni_macros.h>

static jbyteArray toByteArray(JNIEnv* env, const char* bytes, size_t size) {
  jbyteArray array = env->NewByteArray(static_cast<jsize>(size));
  if (array != nullptr) {
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte*>(bytes));
  }
  return array;
}

static jbyteArray HostTimeZone_getTz(JNIEnv* env, jclass) {
  const char* tz = getenv("TZ");
  return tz != nullptr ? toByteArray(env, tz, strlen(tz)) : nullptr;
}

static jbyteArray HostTimeZone_readLink(JNIEnv* env, jclass, jstring javaPath) {
  ScopedUtfChars path(env, javaPath);
  if (path.c_str() == nullptr) {
    return nullptr;
  }
  char target[PATH_MAX];
  ssize_t size = readlink(path.c_str(), target, sizeof(target));
  return size >= 0 ? toByteArray(env, target, static_cast<size_t>(size)) : nullptr;
}

static jint HostTimeZone_getLocalOffsetSeconds(JNIEnv*, jclass) {
  // localtime_r alone needn't look at TZ again.
  tzset();
  time_t now = time(nullptr);
  struct tm local;
  return localtime_r(&now, &local) != nullptr ? static_cast<jint>(local.tm_gmtoff) : 0;
}

static JNINativeMethod gMethods[] = {
  NATIVE_METHOD(HostTimeZone, getLocalOffsetSeconds, "()I"),
  NATIVE_METHOD(HostTimeZone, getTz, "()[B"),
  NATIVE_METHOD(HostTimeZone, readLink, "(Ljava/lang/String;)[B"),
};
void register_libcore_util_HostTimeZone(JNIEnv* env) {
  jniRegisterNativeMethods(env, "libcore/util/HostTimeZone", gMethods, NELEM(gMethods));
}
