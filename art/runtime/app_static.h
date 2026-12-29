/* SPDX-License-Identifier: MIT */
// Static fields of shared classes that have a value per run of an app in a VM that runs several
// apps (-Xone-process): those with the annotation java.lang.ref.AppStatic.
#ifndef ART_RUNTIME_APP_STATIC_H_
#define ART_RUNTIME_APP_STATIC_H_

#include <stdint.h>

#include "base/locks.h"
#include "base/macros.h"
#include "obj_ptr.h"

namespace art {

class ArtField;
union JValue;

namespace mirror {
class Class;
class Object;
}  // namespace mirror

namespace app_static {

// Marks the annotated fields of klass, a shared class, for ArtField's accessors, which then call the
// functions below. Comes after the encoded static values are written, which are the VM's, and before
// <clinit>.
void MarkFields(ObjPtr<mirror::Class> klass) REQUIRES_SHARED(Locks::mutator_lock_);

// The access flags of a marked field as its class declares them.
uint32_t DeclaredFlags(uint32_t access_flags);

// The CleanupDomain of the run whose values the calling thread uses; null on a thread of no app and in
// the initializer of a shared class.
ObjPtr<mirror::Object> CurrentDomain() REQUIRES_SHARED(Locks::mutator_lock_);

// The value of a marked field that the calling thread's run has, on a thread of no app the one that
// those have from the first run on, or the VM's: in the initializer of a shared class, and when neither
// has set one. A primitive value is the bits
// of its type. None of these suspends the thread. They read and write the VM's value themselves so
// that ArtField's accessors have nothing to keep across the call.
ObjPtr<mirror::Object> GetObject(ArtField* field) REQUIRES_SHARED(Locks::mutator_lock_);
uint64_t GetPrimitive(ArtField* field) REQUIRES_SHARED(Locks::mutator_lock_);
void SetObject(ArtField* field, ObjPtr<mirror::Object> value)
    REQUIRES_SHARED(Locks::mutator_lock_);
void SetPrimitive(ArtField* field, uint64_t bits) REQUIRES_SHARED(Locks::mutator_lock_);

// The value of a marked field, for callers that don't know its type at compile time.
void Read(ArtField* field, /*out*/ JValue* value) REQUIRES_SHARED(Locks::mutator_lock_);
void Write(ArtField* field, const JValue& value) REQUIRES_SHARED(Locks::mutator_lock_);

// Sets the value that the run of cleanup_domain has.
void SetFor(ObjPtr<mirror::Object> cleanup_domain, ArtField* field, ObjPtr<mirror::Object> value)
    REQUIRES_SHARED(Locks::mutator_lock_);

// The VM's value on any thread; also of an ordinary static field.
ObjPtr<mirror::Object> GetForVm(ArtField* field) REQUIRES_SHARED(Locks::mutator_lock_);
void SetForVm(ArtField* field, ObjPtr<mirror::Object> value) REQUIRES_SHARED(Locks::mutator_lock_);

}  // namespace app_static
}  // namespace art

#endif  // ART_RUNTIME_APP_STATIC_H_
