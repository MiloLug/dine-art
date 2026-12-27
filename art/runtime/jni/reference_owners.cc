/* SPDX-License-Identifier: MIT */
#include "jni/reference_owners.h"

#include <sys/mman.h>

#include "base/mutex-inl.h"
#include "thread-current-inl.h"

namespace art {

std::unique_ptr<ReferenceOwners> ReferenceOwners::Create(size_t table_size,
                                                         std::string* error_msg) {
  std::unique_ptr<ReferenceOwners> result(new ReferenceOwners());
  for (MemMap& map : result->owners_) {
    map = MemMap::MapAnonymous("reference owners",
                               table_size * sizeof(ReferenceOwner*),
                               PROT_READ | PROT_WRITE,
                               /*low_4gb=*/ false,
                               error_msg);
    if (!map.IsValid()) {
      return nullptr;
    }
  }
  return result;
}

ReferenceOwner* ReferenceOwners::Of(void* tag) {
  if (tag == nullptr) {
    return nullptr;
  }
  MutexLock mu(Thread::Current(), lock_);
  return &by_tag_[tag];
}

}  // namespace art
