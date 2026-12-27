/* SPDX-License-Identifier: MIT */
// What Android tells a process about its one app, which with -Xone-process each run of an app has for
// itself: the target SDK, the package name and the data directory. Without the option, on a thread of
// no app and for a run without the value it's the VM's (Runtime::GetTargetSdkVersion and so on).
#ifndef ART_RUNTIME_APP_INFO_H_
#define ART_RUNTIME_APP_INFO_H_

#include <jni.h>
#include <stdint.h>

#include <string>

#include "base/locks.h"
#include "obj_ptr.h"

namespace art {

class ArtMethod;
class Thread;

namespace mirror {
class Class;
}  // namespace mirror

namespace app_info {

// For what the calling thread does now.
uint32_t TargetSdkVersion() REQUIRES_SHARED(Locks::mutator_lock_);

// For the code of klass, which thread loads or runs; thread is the caller or suspended. A shared class
// is verified once for all apps: the VM's.
uint32_t TargetSdkVersionFor(ObjPtr<mirror::Class> klass, Thread* thread)
    REQUIRES_SHARED(Locks::mutator_lock_);

std::string PackageName();
std::string DataDirectory();

// Sets them for the calling thread's run; false, and nothing is set, when they are the VM's.
bool SetPackageName(JNIEnv* env, jstring name);
bool SetDataDirectory(JNIEnv* env, jstring directory);

}  // namespace app_info
}  // namespace art

#endif  // ART_RUNTIME_APP_INFO_H_
