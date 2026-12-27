/* SPDX-License-Identifier: MIT */
#include "embedder.h"

namespace {

// The value of a static field, boxed.
jobject Get(JNIEnv *env, jclass, jclass holder, jstring name, jstring signature) {
  const char *type = env->GetStringUTFChars(signature, nullptr);
  const char *chars = env->GetStringUTFChars(name, nullptr);
  jfieldID field = env->GetStaticFieldID(holder, chars, type);
  env->ReleaseStringUTFChars(name, chars);
  char kind = type[0];
  env->ReleaseStringUTFChars(signature, type);
  if (field == nullptr) return nullptr;
  jvalue value;
  const char *box, *of;
  switch (kind) {
#define CASE(letter, chr, member, Type, Box)                    \
  case chr:                                                     \
    value.member = env->GetStatic##Type##Field(holder, field);  \
    box = "java/lang/" #Box;                                    \
    of = "(" #letter ")Ljava/lang/" #Box ";";                   \
    break;
    CASE(Z, 'Z', z, Boolean, Boolean)
    CASE(B, 'B', b, Byte, Byte)
    CASE(C, 'C', c, Char, Character)
    CASE(S, 'S', s, Short, Short)
    CASE(I, 'I', i, Int, Integer)
    CASE(J, 'J', j, Long, Long)
    CASE(F, 'F', f, Float, Float)
    CASE(D, 'D', d, Double, Double)
#undef CASE
    default: return env->GetStaticObjectField(holder, field);
  }
  jclass cls = env->FindClass(box);
  return env->CallStaticObjectMethodA(cls, env->GetStaticMethodID(cls, "valueOf", of), &value);
}

void SetInt(JNIEnv *env, jclass, jclass holder, jstring name, jint value) {
  const char *chars = env->GetStringUTFChars(name, nullptr);
  env->SetStaticIntField(holder, env->GetStaticFieldID(holder, chars, "I"), value);
  env->ReleaseStringUTFChars(name, chars);
}

void SetLong(JNIEnv *env, jclass, jclass holder, jstring name, jlong value) {
  const char *chars = env->GetStringUTFChars(name, nullptr);
  env->SetStaticLongField(holder, env->GetStaticFieldID(holder, chars, "J"), value);
  env->ReleaseStringUTFChars(name, chars);
}

void SetObject(JNIEnv *env, jclass, jclass holder, jstring name, jstring signature, jobject value) {
  const char *chars = env->GetStringUTFChars(name, nullptr);
  const char *type = env->GetStringUTFChars(signature, nullptr);
  env->SetStaticObjectField(holder, env->GetStaticFieldID(holder, chars, type), value);
  env->ReleaseStringUTFChars(name, chars);
  env->ReleaseStringUTFChars(signature, type);
}

const JNINativeMethod kMethods[] = {
    NATIVE("jniGet", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;", Get),
    NATIVE("jniSetInt", "(Ljava/lang/Class;Ljava/lang/String;I)V", SetInt),
    NATIVE("jniSetLong", "(Ljava/lang/Class;Ljava/lang/String;J)V", SetLong),
    NATIVE("jniSetObject",
           "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V", SetObject),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass main) {
  return env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
