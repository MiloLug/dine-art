/* SPDX-License-Identifier: MIT */
#include "java_lang_ref_CleanupDomain.h"

#include "app_static.h"
#include "art_field-inl.h"
#include "jni/jni_internal.h"
#include "mirror/class-inl.h"
#include "mirror/object-inl.h"
#include "mirror/string-inl.h"
#include "native_util.h"
#include "nativehelper/jni_macros.h"
#include "scoped_thread_state_change-inl.h"
#include "thread_list.h"
#include "well_known_classes.h"

namespace art {

// The class is initialized: a field isn't marked before.
static ArtField* FindStatic(ScopedObjectAccess& soa, jclass holder, jstring name)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  ObjPtr<mirror::Class> klass = soa.Decode<mirror::Class>(holder);
  const std::string wanted = soa.Decode<mirror::String>(name)->ToModifiedUtf8();
  for (ArtField& field : klass->GetSFields()) {
    if (wanted == field.GetName()) {
      return &field;
    }
  }
  LOG(FATAL) << klass->PrettyClass() << " has no static field " << wanted;
  UNREACHABLE();
}

static void CleanupDomain_setStatic(JNIEnv* env, jobject domain, jclass holder, jstring name,
                                    jobject value) {
  ScopedObjectAccess soa(env);
  app_static::SetFor(soa.Decode<mirror::Object>(domain), FindStatic(soa, holder, name),
                     soa.Decode<mirror::Object>(value));
}

static jobject CleanupDomain_vmStatic(JNIEnv* env, jclass, jclass holder, jstring name) {
  ScopedObjectAccess soa(env);
  return soa.AddLocalReference<jobject>(app_static::GetForVm(FindStatic(soa, holder, name)));
}

static void CleanupDomain_setVmStatic(JNIEnv* env, jclass, jclass holder, jstring name,
                                      jobject value) {
  ScopedObjectAccess soa(env);
  app_static::SetForVm(FindStatic(soa, holder, name), soa.Decode<mirror::Object>(value));
}

static void CleanupDomain_publishOutside(JNIEnv* env, jclass, jobject made, jclass holder,
                                         jstring name) {
  ArtField* field;
  {
    ScopedObjectAccess soa(env);
    field = FindStatic(soa, holder, name);
  }
  ScopedSuspendAll all(__FUNCTION__);
  ObjPtr<mirror::Object> outside = Thread::Current()->DecodeJObject(made);
  app_static::SetFor(outside, field, app_static::GetForVm(field));
  app_static::SetForVm(
      jni::DecodeArtField(WellKnownClasses::java_lang_ref_CleanupDomain_outside), outside);
}

static JNINativeMethod gMethods[] = {
  NATIVE_METHOD(CleanupDomain, publishOutside,
                "(Ljava/lang/ref/CleanupDomain;Ljava/lang/Class;Ljava/lang/String;)V"),
  NATIVE_METHOD(CleanupDomain, setStatic, "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)V"),
  NATIVE_METHOD(CleanupDomain, setVmStatic, "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)V"),
  NATIVE_METHOD(CleanupDomain, vmStatic, "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;"),
};

void register_java_lang_ref_CleanupDomain(JNIEnv* env) {
  REGISTER_NATIVE_METHODS("java/lang/ref/CleanupDomain");
}

}  // namespace art
