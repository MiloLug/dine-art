/* SPDX-License-Identifier: MIT */
// Natives for Calls: JNI calls that break the rules.
#include <JNIHelp.h>
#include <jni.h>
#include <unistd.h>

#include <atomic>
#include <string>
#include <thread>

#include "embedder.h"
#include "failures.h"

namespace {

// Of the class Members, found once with good references.
struct Members {
  jclass cls;
  jmethodID constructor, method, statik, takes_string;
  jfieldID object, integer, static_object, static_integer;
  jobject reflected_method, reflected_field;
  jobject instance;
  jstring string;
  jintArray ints;
  jobjectArray objects;
} m;

void Init(JNIEnv *env, jclass, jobject instance, jobject method, jobject field) {
  m.instance = env->NewGlobalRef(instance);
  m.cls = static_cast<jclass>(env->NewGlobalRef(env->GetObjectClass(instance)));
  m.constructor = env->GetMethodID(m.cls, "<init>", "()V");
  m.method = env->GetMethodID(m.cls, "method", "()I");
  m.statik = env->GetStaticMethodID(m.cls, "statik", "()I");
  m.takes_string = env->GetMethodID(m.cls, "takesString", "(Ljava/lang/String;)I");
  m.object = env->GetFieldID(m.cls, "object", "Ljava/lang/Object;");
  m.integer = env->GetFieldID(m.cls, "integer", "I");
  m.static_object = env->GetStaticFieldID(m.cls, "staticObject", "Ljava/lang/Object;");
  m.static_integer = env->GetStaticFieldID(m.cls, "staticInteger", "I");
  m.reflected_method = env->NewGlobalRef(method);
  m.reflected_field = env->NewGlobalRef(field);
  m.string = static_cast<jstring>(env->NewGlobalRef(env->NewStringUTF("string")));
  m.ints = static_cast<jintArray>(env->NewGlobalRef(env->NewIntArray(4)));
  m.objects = static_cast<jobjectArray>(
      env->NewGlobalRef(env->NewObjectArray(4, env->FindClass("java/lang/Object"), nullptr)));
}

// Every function that needs the object of its reference. true: it answered as after a failure.
struct Use {
  const char *name;
  bool (*call)(JNIEnv *env, jobject bad);
};

#define USE(name, result) {name, [](JNIEnv *env, jobject bad) -> bool { return (result); }}
#define CLASS static_cast<jclass>(bad)
#define STRING static_cast<jstring>(bad)
#define INTS static_cast<jintArray>(bad)
#define OBJECTS static_cast<jobjectArray>(bad)

jint gInt = 1;
jchar gChar;
char gBytes[8];

const Use kUses[] = {
    USE("FromReflectedMethod", env->FromReflectedMethod(bad) == nullptr),
    USE("FromReflectedField", env->FromReflectedField(bad) == nullptr),
    USE("GetSuperclass", env->GetSuperclass(CLASS) == nullptr),
    USE("IsAssignableFrom 1", !env->IsAssignableFrom(CLASS, m.cls)),
    USE("IsAssignableFrom 2", !env->IsAssignableFrom(m.cls, CLASS)),
    USE("ThrowNew", env->ThrowNew(CLASS, "") != JNI_OK && !env->ExceptionCheck()),
    USE("AllocObject", env->AllocObject(CLASS) == nullptr),
    USE("NewObject", env->NewObject(CLASS, m.constructor) == nullptr),
    USE("GetObjectClass", env->GetObjectClass(bad) == nullptr),
    USE("IsInstanceOf 1", !env->IsInstanceOf(bad, m.cls)),
    USE("IsInstanceOf 2", !env->IsInstanceOf(m.instance, CLASS)),
    USE("GetMethodID", env->GetMethodID(CLASS, "method", "()I") == nullptr),
    USE("GetStaticMethodID", env->GetStaticMethodID(CLASS, "statik", "()I") == nullptr),
    USE("CallIntMethod", env->CallIntMethod(bad, m.method) == 0),
    USE("CallNonvirtualIntMethod", env->CallNonvirtualIntMethod(bad, m.cls, m.method) == 0),
    USE("GetFieldID", env->GetFieldID(CLASS, "integer", "I") == nullptr),
    USE("GetStaticFieldID", env->GetStaticFieldID(CLASS, "staticInteger", "I") == nullptr),
    USE("GetObjectField", env->GetObjectField(bad, m.object) == nullptr),
    USE("GetIntField", env->GetIntField(bad, m.integer) == 0),
    USE("SetObjectField", (env->SetObjectField(bad, m.object, nullptr), true)),
    USE("SetIntField", (env->SetIntField(bad, m.integer, 1), true)),
    USE("GetStringLength", env->GetStringLength(STRING) == 0),
    USE("GetStringUTFLength", env->GetStringUTFLength(STRING) == 0),
    USE("GetStringChars", env->GetStringChars(STRING, nullptr) == nullptr),
    USE("GetStringUTFChars", env->GetStringUTFChars(STRING, nullptr) == nullptr),
    USE("GetStringCritical", env->GetStringCritical(STRING, nullptr) == nullptr),
    USE("GetStringRegion", (env->GetStringRegion(STRING, 0, 1, &gChar), true)),
    USE("GetStringUTFRegion", (env->GetStringUTFRegion(STRING, 0, 1, gBytes), true)),
    USE("GetArrayLength", env->GetArrayLength(INTS) == 0),
    USE("NewObjectArray", env->NewObjectArray(1, CLASS, nullptr) == nullptr),
    USE("GetObjectArrayElement", env->GetObjectArrayElement(OBJECTS, 0) == nullptr),
    USE("SetObjectArrayElement", (env->SetObjectArrayElement(OBJECTS, 0, nullptr), true)),
    USE("GetIntArrayElements", env->GetIntArrayElements(INTS, nullptr) == nullptr),
    USE("ReleaseIntArrayElements", (env->ReleaseIntArrayElements(INTS, &gInt, JNI_ABORT), true)),
    USE("GetIntArrayRegion", (env->GetIntArrayRegion(INTS, 0, 1, &gInt), true)),
    USE("SetIntArrayRegion", (env->SetIntArrayRegion(INTS, 0, 1, &gInt), true)),
    USE("GetPrimitiveArrayCritical", env->GetPrimitiveArrayCritical(INTS, nullptr) == nullptr),
    USE("RegisterNatives", env->RegisterNatives(CLASS, nullptr, 0) != JNI_OK),
    USE("UnregisterNatives", env->UnregisterNatives(CLASS) != JNI_OK),
    USE("MonitorEnter", env->MonitorEnter(bad) != JNI_OK),
    USE("MonitorExit", env->MonitorExit(bad) != JNI_OK),
};
constexpr int kUseCount = sizeof(kUses) / sizeof(kUses[0]);

enum Kind { kDeletedGlobal, kDeletedWeak, kDeletedLocal, kClearedWeak };

jint Uses(JNIEnv *, jclass) { return kUseCount; }
jstring UseName(JNIEnv *env, jclass, jint use) { return env->NewStringUTF(kUses[use].name); }

jboolean UseBad(JNIEnv *env, jclass, jint use, jint kind, jobject weak_holder) {
  jobject bad = nullptr;
  switch (kind) {
    case kDeletedGlobal:
      env->DeleteGlobalRef(bad = env->NewGlobalRef(m.instance));
      break;
    case kDeletedWeak:
      env->DeleteWeakGlobalRef(bad = env->NewWeakGlobalRef(m.instance));
      break;
    case kDeletedLocal:
      env->DeleteLocalRef(bad = env->NewLocalRef(m.instance));
      break;
    default:
      bad = reinterpret_cast<jobject>(static_cast<intptr_t>(env->GetLongField(
          weak_holder, env->GetFieldID(env->GetObjectClass(weak_holder), "weak", "J"))));
  }
  return kUses[use].call(env, bad);
}

jlong NewWeak(JNIEnv *env, jclass, jobject object) {
  return reinterpret_cast<intptr_t>(env->NewWeakGlobalRef(object));
}

// The second delete finds another reference in the first one's place.
template <typename Add, typename Delete>
void DeleteStale(Add add, Delete del) {
  jobject stale = add();
  del(stale);
  jobject other = add();
  del(stale);
  del(other);
}

void DeleteTwice(JNIEnv *env, jclass, jint kind) {
  switch (kind) {
    case kDeletedGlobal:
      return DeleteStale([&] { return env->NewGlobalRef(m.instance); },
                         [&](jobject ref) { env->DeleteGlobalRef(ref); });
    case kDeletedWeak:
      return DeleteStale([&] { return env->NewWeakGlobalRef(m.instance); },
                         [&](jobject ref) { env->DeleteWeakGlobalRef(ref); });
    default:
      return DeleteStale([&] { return env->NewLocalRef(m.instance); },
                         [&](jobject ref) { env->DeleteLocalRef(ref); });
  }
}

void WrongArgument(JNIEnv *env, jclass, jobject lock) {
  jvalue args[1];
  args[0].l = lock;
  env->CallIntMethodA(m.instance, m.takes_string, args);
}
void WrongConstructorArgument(JNIEnv *env, jclass, jobject lock) {
  jclass string = env->FindClass("java/lang/String");
  env->NewObject(string, env->GetMethodID(string, "<init>", "([C)V"), lock);
}
// A result would be an object whose constructor hasn't run.
jobject Unconstructed(JNIEnv *env, jclass, jobject lock) {
  jmethodID constructor = env->GetMethodID(m.cls, "<init>", "(Ljava/lang/String;)V");
  jobject object = env->NewObject(m.cls, constructor, lock);
  jvalue arg;
  arg.l = lock;
  return object != nullptr ? object : env->NewObjectA(m.cls, constructor, &arg);
}
// Pops a frame of its own and then the caller's, which has to be the one that the caller pushed.
void PopsDeleted(JNIEnv *env, jclass, jobject lock) {
  jobject deleted = env->NewGlobalRef(lock);
  env->DeleteGlobalRef(deleted);
  env->PushLocalFrame(16);
  for (int i = 0; i < 8; i++) env->NewLocalRef(lock);
  env->PopLocalFrame(deleted);
}
// The frame goes, although the survivor is no reference.
jstring PopsDeletedFirst(JNIEnv *env, jclass calls, jobject lock) {
  jobject before = env->NewLocalRef(lock);
  PopsDeleted(env, calls, lock);
  jobject after = env->NewLocalRef(lock);
  bool right = reinterpret_cast<intptr_t>(after) >> 4 == (reinterpret_cast<intptr_t>(before) >> 4) + 1;
  return right ? nullptr : env->NewStringUTF("a frame is left");
}
jstring PopsAfter(JNIEnv *env, jclass calls, jobject lock) {
  jobject before = env->NewLocalRef(lock);
  env->PushLocalFrame(16);
  env->CallStaticVoidMethod(calls, env->GetStaticMethodID(calls, "popsDeletedBelow", "(Ljava/lang/Object;)V"), lock);
  env->PopLocalFrame(nullptr);
  jobject after = env->NewLocalRef(lock);
  // the slot after before's, or a frame is left
  bool right = reinterpret_cast<intptr_t>(after) >> 4 == (reinterpret_cast<intptr_t>(before) >> 4) + 1;
  return right ? nullptr : env->NewStringUTF("a frame is left");
}
void PopsNothing(JNIEnv *env, jclass, jobject) { env->PopLocalFrame(nullptr); }
void LeavesFrame(JNIEnv *env, jclass, jobject) { env->PushLocalFrame(16); }
// The other native method has no frame of its own to pop, or leaves one.
jstring NestsInFrame(JNIEnv *env, jclass calls, const char *other, jobject lock) {
  jmethodID nested = env->GetStaticMethodID(calls, other, "(Ljava/lang/Object;)V");
  jobject before = env->NewLocalRef(lock);
  env->PushLocalFrame(16);
  for (int i = 0; i < 4; i++) env->NewLocalRef(lock);
  env->CallStaticVoidMethod(calls, nested, lock);
  for (int i = 0; i < 4; i++) env->NewLocalRef(lock);
  env->PopLocalFrame(nullptr);
  jobject after = env->NewLocalRef(lock);
  bool right = reinterpret_cast<intptr_t>(after) >> 4 == (reinterpret_cast<intptr_t>(before) >> 4) + 1;
  return right ? nullptr : env->NewStringUTF("a wrong frame");
}
jstring NestsPop(JNIEnv *env, jclass calls, jobject lock) {
  return NestsInFrame(env, calls, "popsNothingBelow", lock);
}
jstring NestsPush(JNIEnv *env, jclass calls, jobject lock) {
  return NestsInFrame(env, calls, "leavesFrameBelow", lock);
}
void ExitsDeleted(JNIEnv *env, jclass, jobject lock) {
  jobject ref = env->NewGlobalRef(lock);
  env->MonitorEnter(ref);
  env->DeleteGlobalRef(ref);
  env->MonitorExit(ref);
}
jstring BadDescriptor(JNIEnv *env, jclass, jobject) {
  jobject deleted = env->NewGlobalRef(m.instance);
  env->DeleteGlobalRef(deleted);
  return jniGetFDFromFileDescriptor(env, deleted) == -1 ? nullptr : env->NewStringUTF("a descriptor");
}
void NullReceiver(JNIEnv *env, jclass, jobject) { env->CallIntMethod(nullptr, m.method); }
void NullNonvirtualReceiver(JNIEnv *env, jclass, jobject) {
  env->CallNonvirtualIntMethod(nullptr, m.cls, m.method);
}
void ReleaseNullArray(JNIEnv *env, jclass, jobject) {
  env->GetPrimitiveArrayCritical(m.ints, nullptr);
  env->ReleasePrimitiveArrayCritical(m.ints, nullptr, 0);
}
void ReleaseNullString(JNIEnv *env, jclass, jobject) {
  env->GetStringCritical(m.string, nullptr);
  env->ReleaseStringCritical(m.string, nullptr);
}
void ReleaseOfNothing(JNIEnv *env, jclass, jobject) {
  env->ReleasePrimitiveArrayCritical(m.ints, &gInt, 0);
}
// The refused get leaves nothing that the next call could stumble over.
void RefusedCritical(JNIEnv *env, jclass, jobject) {
  jobject deleted = env->NewGlobalRef(m.ints);
  env->DeleteGlobalRef(deleted);
  env->GetPrimitiveArrayCritical(static_cast<jarray>(deleted), nullptr);
  env->GetObjectClass(m.instance);
}
void CallInCritical(JNIEnv *env, jclass, jobject) {
  jint *ints = static_cast<jint *>(env->GetPrimitiveArrayCritical(m.ints, nullptr));
  env->GetObjectClass(m.instance);
  env->ReleasePrimitiveArrayCritical(m.ints, ints, 0);
}
// The other native method's end isn't the end of this one's region.
void NestsInCritical(JNIEnv *env, jclass calls, jobject lock) {
  jmethodID nested = env->GetStaticMethodID(calls, "nestedInCritical", "(Ljava/lang/Object;)V");
  void *ints = env->GetPrimitiveArrayCritical(m.ints, nullptr);
  env->CallStaticVoidMethod(calls, nested, lock);
  env->ReleasePrimitiveArrayCritical(m.ints, ints, 0);
}
// The region goes on without the pointer that the other native method hasn't given back.
void NestsKeptCritical(JNIEnv *env, jclass calls, jobject lock) {
  jmethodID nested = env->GetStaticMethodID(calls, "nestedKeepsCritical", "(Ljava/lang/Object;)V");
  void *ints = env->GetPrimitiveArrayCritical(m.ints, nullptr);
  env->CallStaticVoidMethod(calls, nested, lock);
  env->ReleasePrimitiveArrayCritical(m.ints, ints, 0);
}
void KeepsCritical(JNIEnv *env, jclass, jobject) {
  env->GetPrimitiveArrayCritical(m.ints, nullptr);
  env->GetStringCritical(m.string, nullptr);
}
void KeepsMonitor(JNIEnv *env, jclass, jobject lock) {
  env->MonitorEnter(lock);
  env->MonitorEnter(lock);
}
void KeepsMonitorOfDeleted(JNIEnv *env, jclass, jobject lock) {
  jobject ref = env->NewGlobalRef(lock);
  env->MonitorEnter(ref);
  env->DeleteGlobalRef(ref);
}
void ExitsAnothers(JNIEnv *env, jclass, jobject lock) { env->MonitorExit(lock); }
void ExitsItsOwn(JNIEnv *env, jclass calls, jobject) { env->MonitorExit(calls); }
void EntersAndCalls(JNIEnv *env, jclass calls, jobject lock) {
  env->MonitorEnter(lock);
  env->CallStaticVoidMethod(calls,
                            env->GetStaticMethodID(calls, "nested", "(Ljava/lang/Object;)V"), lock);
  env->MonitorExit(lock);
}
jstring ReturnsWrongType(JNIEnv *, jclass, jobject lock) { return static_cast<jstring>(lock); }
jstring ReturnsDeleted(JNIEnv *env, jclass, jobject) {
  jobject ref = env->NewGlobalRef(m.string);
  env->DeleteGlobalRef(ref);
  return static_cast<jstring>(ref);
}

// Makes calls with this thread's env on another one.
void OtherThreadsEnv(JNIEnv *env, jclass, jobject) {
  std::thread([env] {
    JNIEnv *own;
    JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("other"), nullptr};
    gVm->AttachCurrentThread(&own, &args);
    env->GetVersion();
    env->GetObjectClass(m.instance);
    gVm->DetachCurrentThread();
  }).join();
}

std::atomic<bool> gLoops{false};
std::atomic<int> gAllocated{0};
// A loop that never looks for its app's stop: allocates in a critical region until endLoop.
void LoopsInCritical(JNIEnv *env, jclass) {
  void *ints = env->GetPrimitiveArrayCritical(m.ints, nullptr);
  gLoops = true;
  while (gLoops) {
    if (jbyteArray bytes = env->NewByteArray(64 * 1024)) {
      ++gAllocated;
      env->DeleteLocalRef(bytes);
    }
  }
  env->ReleasePrimitiveArrayCritical(m.ints, ints, 0);
}
jint Allocated(JNIEnv *, jclass) { return gAllocated; }
void EndLoop(JNIEnv *, jclass) { gLoops = false; }
// A loop of native code alone, as a service of all apps: true when it still works after a critical
// region that it never leaves.
jboolean NativeService(JNIEnv *caller, jclass calls) {
  bool works = false;
  auto shared = static_cast<jclass>(caller->NewGlobalRef(calls));
  std::thread([&] {
    JNIEnv *env;
    JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("native service"), nullptr};
    gVm->AttachCurrentThread(&env, &args);
    NestsKeptCritical(env, shared, nullptr);
    KeepsCritical(env, nullptr, nullptr);
    env->GetObjectClass(m.instance);
    works = env->GetObjectClass(m.instance) != nullptr && env->CallIntMethod(m.instance, m.method) == 7;
    gVm->DetachCurrentThread();
  }).join();
  caller->DeleteGlobalRef(shared);
  return works;
}

std::atomic<bool> gWaits{false}, gGo{false};

void FailsLate(JNIEnv *env, jclass, jobject lock) {
  gWaits = true;
  while (!gGo) usleep(1000);
  NullReceiver(env, nullptr, lock);
  KeepsMonitor(env, nullptr, lock);
}
jboolean Waits(JNIEnv *, jclass) { return gWaits; }
void Go(JNIEnv *, jclass) { gGo = true; }

const JNINativeMethod kMethods[] = {
    NATIVE("init", "(Ljava/lang/Object;Ljava/lang/reflect/Method;Ljava/lang/reflect/Field;)V", Init),
    NATIVE("uses", "()I", Uses),
    NATIVE("useName", "(I)Ljava/lang/String;", UseName),
    NATIVE("useBad", "(IILCalls$Weak;)Z", UseBad),
    NATIVE("newWeak", "(Ljava/lang/Object;)J", NewWeak),
    NATIVE("deleteTwice", "(I)V", DeleteTwice),
    NATIVE("wrongArgument", "(Ljava/lang/Object;)V", WrongArgument),
    NATIVE("wrongConstructorArgument", "(Ljava/lang/Object;)V", WrongConstructorArgument),
    NATIVE("unconstructed", "(Ljava/lang/Object;)Ljava/lang/Object;", Unconstructed),
    NATIVE("popsDeleted", "(Ljava/lang/Object;)V", PopsDeleted),
    NATIVE("popsDeletedFirst", "(Ljava/lang/Object;)Ljava/lang/String;", PopsDeletedFirst),
    NATIVE("popsAfter", "(Ljava/lang/Object;)Ljava/lang/String;", PopsAfter),
    NATIVE("popsNothing", "(Ljava/lang/Object;)V", PopsNothing),
    NATIVE("leavesFrame", "(Ljava/lang/Object;)V", LeavesFrame),
    NATIVE("nestsPop", "(Ljava/lang/Object;)Ljava/lang/String;", NestsPop),
    NATIVE("nestsPush", "(Ljava/lang/Object;)Ljava/lang/String;", NestsPush),
    NATIVE("exitsDeleted", "(Ljava/lang/Object;)V", ExitsDeleted),
    NATIVE("badDescriptor", "(Ljava/lang/Object;)Ljava/lang/String;", BadDescriptor),
    NATIVE("nativeService", "()Z", NativeService),
    NATIVE("loopsInCritical", "()V", LoopsInCritical),
    NATIVE("allocated", "()I", Allocated),
    NATIVE("endLoop", "()V", EndLoop),
    NATIVE("nullReceiver", "(Ljava/lang/Object;)V", NullReceiver),
    NATIVE("nullNonvirtualReceiver", "(Ljava/lang/Object;)V", NullNonvirtualReceiver),
    NATIVE("releaseNullArray", "(Ljava/lang/Object;)V", ReleaseNullArray),
    NATIVE("releaseNullString", "(Ljava/lang/Object;)V", ReleaseNullString),
    NATIVE("releaseOfNothing", "(Ljava/lang/Object;)V", ReleaseOfNothing),
    NATIVE("refusedCritical", "(Ljava/lang/Object;)V", RefusedCritical),
    NATIVE("callInCritical", "(Ljava/lang/Object;)V", CallInCritical),
    NATIVE("nestsInCritical", "(Ljava/lang/Object;)V", NestsInCritical),
    NATIVE("nestsKeptCritical", "(Ljava/lang/Object;)V", NestsKeptCritical),
    NATIVE("keepsCritical", "(Ljava/lang/Object;)V", KeepsCritical),
    NATIVE("keepsMonitor", "(Ljava/lang/Object;)V", KeepsMonitor),
    NATIVE("keepsMonitorOfDeleted", "(Ljava/lang/Object;)V", KeepsMonitorOfDeleted),
    NATIVE("exitsAnothers", "(Ljava/lang/Object;)V", ExitsAnothers),
    NATIVE("exitsItsOwn", "(Ljava/lang/Object;)V", ExitsItsOwn),
    NATIVE("entersAndCalls", "(Ljava/lang/Object;)V", EntersAndCalls),
    NATIVE("returnsWrongType", "(Ljava/lang/Object;)Ljava/lang/String;", ReturnsWrongType),
    NATIVE("returnsDeleted", "(Ljava/lang/Object;)Ljava/lang/String;", ReturnsDeleted),
    NATIVE("otherThreadsEnv", "(Ljava/lang/Object;)V", OtherThreadsEnv),
    NATIVE("failsLate", "(Ljava/lang/Object;)V", FailsLate),
    NATIVE("waits", "()Z", Waits),
    NATIVE("go", "()V", Go),
};

}  // namespace

bool RegisterCases(JNIEnv *env, jclass) {
  return RegisterFailures(env) &&
         env->RegisterNatives(env->FindClass("Calls"), kMethods,
                              sizeof(kMethods) / sizeof(kMethods[0])) == JNI_OK;
}
