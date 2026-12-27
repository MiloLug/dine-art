/* SPDX-License-Identifier: MIT */
#include "app_info.h"

#include "app_static.h"
#include "app_stop.h"
#include "art_embedder.h"
#include "art_field-inl.h"
#include "jni/jni_internal.h"
#include "mirror/class-inl.h"
#include "mirror/object-inl.h"
#include "mirror/string-inl.h"
#include "nativehelper/scoped_local_ref.h"
#include "runtime.h"
#include "scoped_thread_state_change-inl.h"
#include "thread-current-inl.h"
#include "well_known_classes.h"

namespace art {
namespace app_info {

namespace {

uint32_t TargetSdkVersionOf(ObjPtr<mirror::Object> cleanup_domain)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  const int32_t own = cleanup_domain == nullptr ? 0 :
      jni::DecodeArtField(WellKnownClasses::java_lang_ref_CleanupDomain_targetSdkVersion)
          ->GetInt(cleanup_domain);
  return own > 0 ? static_cast<uint32_t>(own) : Runtime::Current()->GetTargetSdkVersion();
}

std::string TextOr(jfieldID field, const std::string& of_vm) {
  if (Runtime::Current()->IsOneProcess()) {
    ScopedObjectAccess soa(Thread::Current());
    ObjPtr<mirror::Object> domain = app_static::CurrentDomain();
    ObjPtr<mirror::Object> own =
        domain == nullptr ? nullptr : jni::DecodeArtField(field)->GetObject(domain);
    if (own != nullptr) {
      return own->AsString()->ToModifiedUtf8();
    }
  }
  return of_vm;
}

bool SetText(JNIEnv* env, jfieldID field, jstring value) {
  if (!Runtime::Current()->IsOneProcess()) {
    return false;
  }
  ScopedObjectAccess soa(env);
  ObjPtr<mirror::Object> domain = app_static::CurrentDomain();
  if (domain == nullptr) {
    return false;
  }
  jni::DecodeArtField(field)->SetObject</*kTransactionActive=*/ false>(
      domain, soa.Decode<mirror::Object>(value));
  return true;
}

}  // namespace

uint32_t TargetSdkVersion() {
  return TargetSdkVersionOf(
      Runtime::Current()->IsOneProcess() ? app_static::CurrentDomain() : nullptr);
}

uint32_t TargetSdkVersionFor(ObjPtr<mirror::Class> klass, Thread* thread) {
  return TargetSdkVersionOf(
      Runtime::Current()->IsOneProcess() && !app_stop::IsSharedClass(klass) ? thread->GetRunDomain()
                                                                            : nullptr);
}

std::string PackageName() {
  return TextOr(WellKnownClasses::java_lang_ref_CleanupDomain_packageName,
                Runtime::Current()->GetProcessPackageName());
}

std::string DataDirectory() {
  return TextOr(WellKnownClasses::java_lang_ref_CleanupDomain_dataDirectory,
                Runtime::Current()->GetProcessDataDirectory());
}

bool SetPackageName(JNIEnv* env, jstring name) {
  return SetText(env, WellKnownClasses::java_lang_ref_CleanupDomain_packageName, name);
}

bool SetDataDirectory(JNIEnv* env, jstring directory) {
  return SetText(env, WellKnownClasses::java_lang_ref_CleanupDomain_dataDirectory, directory);
}

}  // namespace app_info
}  // namespace art

extern "C" bool art_set_app_info(JNIEnv* env, jobject group, int target_sdk, const char* package,
                                 const char* data_dir) {
  using art::WellKnownClasses;
  if (!art::Runtime::Current()->IsOneProcess()) {
    return false;
  }
  ScopedLocalRef<jobject> domain(
      env, env->GetObjectField(group, WellKnownClasses::java_lang_ThreadGroup_cleanupDomain));
  if (domain == nullptr) {
    return false;
  }
  ScopedLocalRef<jstring> name(env, package == nullptr ? nullptr : env->NewStringUTF(package));
  ScopedLocalRef<jstring> directory(
      env, data_dir == nullptr || env->ExceptionCheck() ? nullptr : env->NewStringUTF(data_dir));
  if (env->ExceptionCheck()) {
    return false;
  }
  env->SetIntField(
      domain.get(), WellKnownClasses::java_lang_ref_CleanupDomain_targetSdkVersion, target_sdk);
  env->SetObjectField(
      domain.get(), WellKnownClasses::java_lang_ref_CleanupDomain_packageName, name.get());
  env->SetObjectField(
      domain.get(), WellKnownClasses::java_lang_ref_CleanupDomain_dataDirectory, directory.get());
  return true;
}
