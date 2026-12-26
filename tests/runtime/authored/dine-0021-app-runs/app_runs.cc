/* SPDX-License-Identifier: MIT */
// Natives for Main. RegisterNatives keeps Java_Main_* symbols out of a shared binary.

#include <jni.h>
#include <pthread.h>
#include <unistd.h>

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#include "art_embedder.h"

namespace {

JavaVM *gVm;

jlong ToLong(void *tag) { return static_cast<jlong>(reinterpret_cast<uintptr_t>(tag)); }
void *ToTag(jlong tag) { return reinterpret_cast<void *>(static_cast<uintptr_t>(tag)); }

JNIEnv *Attach(jobject group) {
  JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char *>("attached"), group};
  JNIEnv *env;
  return gVm->AttachCurrentThread(&env, &args) == JNI_OK ? env : nullptr;
}

void SetTag(JNIEnv *env, jclass, jobject group, jlong tag) {
  jclass cls = env->FindClass("java/lang/ThreadGroup");
  env->SetLongField(group, env->GetFieldID(cls, "embedderTag", "J"), tag);
}

jlong CurrentTag(JNIEnv *, jclass) { return ToLong(art_thread_embedder_tag()); }
jboolean Stop(JNIEnv *env, jclass, jobject group) { return art_stop_app(env, group); }
jboolean IsStopping(JNIEnv *, jclass) { return art_thread_is_stopping(); }
jboolean StopCurrent(JNIEnv *, jclass) { return art_stop_current_thread(); }
jboolean SetAttachGroup(JNIEnv *env, jclass, jobject group) {
  return art_set_default_attach_group(env, group);
}

jobjectArray Threads(JNIEnv *env, jclass, jlong tag) {
  std::vector<std::string> names;
  size_t count = art_app_threads(
      env, ToTag(tag),
      [](const char *name, void *data) {
        static_cast<std::vector<std::string> *>(data)->push_back(name);
      },
      &names);
  if (count != names.size()) return nullptr;
  jobjectArray array = env->NewObjectArray(count, env->FindClass("java/lang/String"), nullptr);
  for (size_t i = 0; i < count; i++) {
    env->SetObjectArrayElement(array, i, env->NewStringUTF(names[i].c_str()));
  }
  return array;
}

// A native thread of a run. It reports what it sees between the steps of Main.
struct Member {
  jobject group;
  bool join;  // attached without a group, then joined; else attached to the group
  pthread_t thread;
  std::atomic<bool> ready{false}, look{false}, end{false}, seen{false};
  std::atomic<bool> mark{false};
  bool in = false, stopping = false, left = false;
  jlong tag = 0;
};

void *RunMember(void *arg) {
  Member *member = static_cast<Member *>(arg);
  JNIEnv *env = Attach(member->join ? nullptr : member->group);
  if (env != nullptr) {
    member->in = !member->join || art_join_thread_group(env, member->group);
    env->ExceptionClear();
    member->tag = ToLong(art_thread_embedder_tag());
  }
  member->ready = true;
  while (!member->look) usleep(100);
  if (env != nullptr) {
    if (member->mark) art_stop_current_thread();
    member->stopping = art_thread_is_stopping();
    if (member->stopping) {
      jclass groups = env->FindClass("java/lang/ThreadGroup");
      jobject outside = env->GetStaticObjectField(
          groups, env->GetStaticFieldID(groups, "mainThreadGroup", "Ljava/lang/ThreadGroup;"));
      member->left = art_join_thread_group(env, outside);
      env->ExceptionClear();
    }
  }
  member->seen = true;
  while (!member->end) usleep(100);
  if (env != nullptr) gVm->DetachCurrentThread();
  return nullptr;
}

jlong MemberNew(JNIEnv *env, jclass, jobject group, jboolean join) {
  Member *member = new Member;
  member->group = env->NewGlobalRef(group);
  member->join = join;
  pthread_create(&member->thread, nullptr, RunMember, member);
  while (!member->ready) usleep(100);
  return ToLong(member);
}

jboolean MemberIsIn(JNIEnv *, jclass, jlong member) { return static_cast<Member *>(ToTag(member))->in; }
jlong MemberTag(JNIEnv *, jclass, jlong member) { return static_cast<Member *>(ToTag(member))->tag; }

// Whether the thread, after it has marked itself if mark, sees itself stopping; then it ends.
jstring MemberEnd(JNIEnv *env, jclass, jlong handle, jboolean mark) {
  Member *member = static_cast<Member *>(ToTag(handle));
  member->mark = mark;
  member->look = true;
  while (!member->seen) usleep(100);
  member->end = true;
  pthread_join(member->thread, nullptr);
  const char *state = member->left ? "left" : member->stopping ? "stops" : "goes on";
  env->DeleteGlobalRef(member->group);
  delete member;
  return env->NewStringUTF(state);
}

// Threads that enter a run again and again until it refuses them.
constexpr int kEntrants = 6;
struct Race {
  jobject group, outside;
  pthread_t threads[kEntrants];
  std::atomic<bool> stopped{false};  // art_stop_app has returned
  std::atomic<int> escaped{0}, attaches_refused{0}, joins_refused{0};

  // Once the stop has returned, every thread in the run is marked.
  void Look() {
    for (int i = 0; i < 20; i++) {
      if (stopped && !art_thread_is_stopping()) {
        escaped++;
        return;
      }
    }
  }
} *gRace;

void *AttachInALoop(void *arg) {
  Race *race = static_cast<Race *>(arg);
  while (race->escaped == 0) {
    if (Attach(race->group) == nullptr) {
      race->attaches_refused++;
      break;
    }
    race->Look();
    gVm->DetachCurrentThread();
  }
  return nullptr;
}

void *JoinInALoop(void *arg) {
  Race *race = static_cast<Race *>(arg);
  JNIEnv *env = Attach(nullptr);
  while (race->escaped == 0 && !art_thread_is_stopping()) {
    if (!art_join_thread_group(env, race->group)) {
      env->ExceptionClear();
      race->joins_refused++;
      break;
    }
    race->Look();
    art_join_thread_group(env, race->outside);
    env->ExceptionClear();
  }
  gVm->DetachCurrentThread();
  return nullptr;
}

void RaceStart(JNIEnv *env, jclass, jobject group, jobject outside) {
  gRace = new Race;
  gRace->group = env->NewGlobalRef(group);
  gRace->outside = env->NewGlobalRef(outside);
  for (int i = 0; i < kEntrants; i++) {
    pthread_create(&gRace->threads[i], nullptr, i % 2 ? AttachInALoop : JoinInALoop, gRace);
  }
}

void RaceStopped(JNIEnv *, jclass) { gRace->stopped = true; }

// {threads that got in unmarked, attaches refused, joins refused}
jintArray RaceEnd(JNIEnv *env, jclass) {
  for (pthread_t thread : gRace->threads) pthread_join(thread, nullptr);
  jint counts[] = {gRace->escaped, gRace->attaches_refused, gRace->joins_refused};
  env->DeleteGlobalRef(gRace->group);
  env->DeleteGlobalRef(gRace->outside);
  delete gRace;
  jintArray array = env->NewIntArray(3);
  env->SetIntArrayRegion(array, 0, 3, counts);
  return array;
}

#define NATIVE(name, signature, function) \
  {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

const JNINativeMethod kMethods[] = {
    NATIVE("setTag", "(Ljava/lang/ThreadGroup;J)V", SetTag),
    NATIVE("currentTag", "()J", CurrentTag),
    NATIVE("stop", "(Ljava/lang/ThreadGroup;)Z", Stop),
    NATIVE("isStopping", "()Z", IsStopping),
    NATIVE("stopCurrent", "()Z", StopCurrent),
    NATIVE("setAttachGroup", "(Ljava/lang/ThreadGroup;)Z", SetAttachGroup),
    NATIVE("threads", "(J)[Ljava/lang/String;", Threads),
    NATIVE("memberNew", "(Ljava/lang/ThreadGroup;Z)J", MemberNew),
    NATIVE("memberIsIn", "(J)Z", MemberIsIn),
    NATIVE("memberTag", "(J)J", MemberTag),
    NATIVE("memberEnd", "(JZ)Ljava/lang/String;", MemberEnd),
    NATIVE("raceStart", "(Ljava/lang/ThreadGroup;Ljava/lang/ThreadGroup;)V", RaceStart),
    NATIVE("raceStopped", "()V", RaceStopped),
    NATIVE("raceEnd", "()[I", RaceEnd),
};

}  // namespace

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
  gVm = vm;
  JNIEnv *env;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass main = env->FindClass("Main");
  if (main == nullptr) return JNI_ERR;
  if (env->RegisterNatives(main, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}
