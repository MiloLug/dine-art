/* SPDX-License-Identifier: MIT */
// Which app's run each global and weak global JNI reference is of, in a VM that runs several apps
// (-Xone-process).
#ifndef ART_RUNTIME_JNI_REFERENCE_OWNERS_H_
#define ART_RUNTIME_JNI_REFERENCE_OWNERS_H_

#include <atomic>
#include <map>
#include <memory>
#include <string>

#include "base/mem_map.h"
#include "base/mutex.h"
#include "indirect_reference_table.h"

namespace art {

// A run of an app, for its references.
struct ReferenceOwner {
  // The report of a run over its limit.
  enum class Report : uint8_t { kNone, kInHook, kDone };

  // Live references: global, then weak global ones, each under its table's lock.
  size_t count[2] = {0, 0};
  std::atomic<Report> report{Report::kNone};
};

class ReferenceOwners {
 public:
  // Null with error_msg set when there is no memory for the owners of table_size entries.
  static std::unique_ptr<ReferenceOwners> Create(size_t table_size, std::string* error_msg);

  // The owner for a run's tag, null for null. Lives as long as the VM.
  ReferenceOwner* Of(void* tag) REQUIRES(!lock_);

  // Below, the caller holds the lock of kind's table, for writing.

  // The entry at index is owner's from now on. Its live references of this kind.
  size_t Add(IndirectRefKind kind, uint32_t index, ReferenceOwner* owner) {
    Owners(kind)[index] = owner;
    return ++owner->count[IndexOf(kind)];
  }

  // The entry at index, of any owner or none, is gone.
  void Remove(IndirectRefKind kind, uint32_t index) {
    ReferenceOwner*& owner = Owners(kind)[index];
    if (owner != nullptr) {
      --owner->count[IndexOf(kind)];
      owner = nullptr;
    }
  }

  const ReferenceOwner* OwnerAt(IndirectRefKind kind, uint32_t index) const {
    return Owners(kind)[index];
  }

 private:
  ReferenceOwners() : lock_("reference owners lock") {}

  static size_t IndexOf(IndirectRefKind kind) {
    DCHECK(kind == kGlobal || kind == kWeakGlobal);
    return kind == kGlobal ? 0 : 1;
  }
  ReferenceOwner** Owners(IndirectRefKind kind) const {
    return reinterpret_cast<ReferenceOwner**>(owners_[IndexOf(kind)].Begin());
  }

  // By the index of the table's entry, null for a free entry and for one of no app.
  MemMap owners_[2];

  Mutex lock_;
  std::map<void*, ReferenceOwner> by_tag_ GUARDED_BY(lock_);
};

}  // namespace art

#endif  // ART_RUNTIME_JNI_REFERENCE_OWNERS_H_
