/* SPDX-License-Identifier: MIT */
#include "app_failure_check.h"

#include "base/mutex-inl.h"
#include "jni/java_vm_ext.h"
#include "jni/reference_owners.h"
#include "runtime.h"
#include "thread-current-inl.h"

extern "C" long art_count_app_references(void* tag, bool weak) {
  art::ReferenceOwners* owners = art::Runtime::Current()->GetJavaVM()->GetReferenceOwners();
  if (owners == nullptr) {
    return -1;
  }
  art::Thread* self = art::Thread::Current();
  const art::ReferenceOwner* owner = owners->Of(tag);
  if (weak) {
    art::MutexLock mu(self, *art::Locks::jni_weak_globals_lock_);
    return owner->count[1];
  }
  art::ReaderMutexLock mu(self, *art::Locks::jni_globals_lock_);
  return owner->count[0];
}
