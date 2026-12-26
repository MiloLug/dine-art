/* SPDX-License-Identifier: MIT */
#include "java_lang_AppEnd.h"

#include "app_stop.h"
#include "art_embedder.h"
#include "jni/jni_internal.h"
#include "mirror/throwable.h"
#include "native_util.h"
#include "nativehelper/jni_macros.h"
#include "runtime.h"
#include "scoped_thread_state_change-inl.h"
#include "thread-inl.h"

namespace art {

static art_app_hooks gHooks;

static_assert(ART_APP_UNCAUGHT == 0 && ART_APP_TIMED_OUT == 1 && ART_APP_SERVICE_LOST == 2,
              "AppEnd.java has the same numbers");

static jboolean AppEnd_handlesExits(JNIEnv*, jclass) {
  return gHooks.exit != nullptr;
}

static jboolean AppEnd_handlesFailures(JNIEnv*, jclass) {
  return gHooks.failed != nullptr;
}

static void ClearHooksException(JNIEnv* env) {
  if (env->ExceptionCheck()) {
    LOG(ERROR) << "an app hook left an exception:";
    env->ExceptionDescribe();
    env->ExceptionClear();
  }
}

static void AppEnd_nativeExit(JNIEnv* env, jclass, jint status, jboolean run_hooks,
                              jthrowable handled) {
  bool may_wait = true;
  if (run_hooks && Runtime::Current()->IsOneProcess()) {
    ScopedObjectAccess soa(env);
    may_wait = !app_stop::MayHoldShared(soa.Self());
  }
  gHooks.exit(env, status, run_hooks, handled, may_wait);
  ClearHooksException(env);
}

static void AppEnd_nativeFailed(JNIEnv* env, jclass, jint what, jobject thread,
                                jthrowable exception) {
  gHooks.failed(env, static_cast<art_app_failure>(what), thread, exception);
  ClearHooksException(env);
}

static void AppEnd_stopThread(JNIEnv* env, jclass) {
  Thread* self = Thread::Current();
  app_stop::StopCurrentThread(self);
  ScopedObjectAccess soa(env);
  self->SetException(Runtime::Current()->GetPreAllocatedThreadDeath());
}

static jboolean AppEnd_isStopping(JNIEnv*, jclass) {
  return art_thread_is_stopping();
}

static void AppEnd_runNoAppCode(JNIEnv*, jclass) {
  app_stop::RunNoAppCode(Thread::Current());
}

static JNINativeMethod gMethods[] = {
  NATIVE_METHOD(AppEnd, handlesExits, "()Z"),
  NATIVE_METHOD(AppEnd, handlesFailures, "()Z"),
  NATIVE_METHOD(AppEnd, isStopping, "()Z"),
  NATIVE_METHOD(AppEnd, nativeExit, "(IZLjava/lang/Throwable;)V"),
  NATIVE_METHOD(AppEnd, nativeFailed, "(ILjava/lang/Thread;Ljava/lang/Throwable;)V"),
  NATIVE_METHOD(AppEnd, runNoAppCode, "()V"),
  NATIVE_METHOD(AppEnd, stopThread, "()V"),
};

void register_java_lang_AppEnd(JNIEnv* env) {
  REGISTER_NATIVE_METHODS("java/lang/AppEnd");
}

}  // namespace art

extern "C" void art_set_app_hooks(const art_app_hooks* hooks) {
  art::gHooks = *hooks;
}
