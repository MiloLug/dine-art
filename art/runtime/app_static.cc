/* SPDX-License-Identifier: MIT */
#include "app_static.h"

#include <atomic>

#include "app_stop.h"
#include "art_field-inl.h"
#include "art_method-inl.h"
#include "dex/dex_file_annotations.h"
#include "jni/jni_internal.h"
#include "jvalue-inl.h"
#include "mirror/array-inl.h"
#include "mirror/class-inl.h"
#include "mirror/object-inl.h"
#include "mirror/object_array-inl.h"
#include "stack.h"
#include "thread-current-inl.h"
#include "thread-inl.h"
#include "well_known_classes.h"

namespace art {
namespace app_static {

namespace {

// CleanupDomain.STATICS_SIZE
constexpr uint32_t kMaxFields = 1u << kAccAppStaticIndexBits;

uint32_t IndexOf(uint32_t field_flags) {
  return (field_flags >> kAccAppStaticIndexShift) & (kMaxFields - 1);
}

// Whether the calling thread runs the initializer of a shared class, which gets the VM's values for
// all apps, and not code of an app that this called.
bool IsInSharedInitializer(Thread* self) REQUIRES_SHARED(Locks::mutator_lock_) {
  if (LIKELY(self->GetStopState()->shared_initializers == 0)) {
    return false;
  }
  bool in_initializer = false;
  StackVisitor::WalkStack(
      [&](const StackVisitor* visitor) REQUIRES_SHARED(Locks::mutator_lock_) {
        ArtMethod* method = visitor->GetMethod();
        if (method == nullptr || method->IsRuntimeMethod() || method->IsProxyMethod()) {
          return true;
        }
        if (!app_stop::IsSharedClass(method->GetDeclaringClass())) {
          return false;
        }
        in_initializer = method->IsClassInitializer();
        return !in_initializer;
      },
      self,
      /* context= */ nullptr,
      StackVisitor::StackWalkKind::kIncludeInlinedFrames);
  return in_initializer;
}

ObjPtr<mirror::ObjectArray<mirror::Object>> StaticsOf(ObjPtr<mirror::Object> cleanup_domain)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  return ObjPtr<mirror::ObjectArray<mirror::Object>>::DownCast(
      jni::DecodeArtField(WellKnownClasses::java_lang_ref_CleanupDomain_statics)
          ->GetObject(cleanup_domain));
}

// The run whose values the calling thread uses, or what holds those of threads of no app; null for the
// VM's.
ALWAYS_INLINE ObjPtr<mirror::Object> HolderInUse() REQUIRES_SHARED(Locks::mutator_lock_) {
  Thread* self = Thread::Current();
  if (UNLIKELY(IsInSharedInitializer(self))) {
    return nullptr;
  }
  ObjPtr<mirror::Object> domain = self->GetRunDomain();
  if (domain != nullptr) {
    return domain;
  }
  // null while the VM starts
  ArtField* outside = jni::DecodeArtField(WellKnownClasses::java_lang_ref_CleanupDomain_outside);
  return outside == nullptr ? nullptr : GetForVm(outside);
}

MemberOffset Slot(uint32_t field_flags) {
  return mirror::ObjectArray<mirror::Object>::OffsetOfElement(IndexOf(field_flags));
}

MemberOffset BitsOffset(uint32_t field_flags) {
  return MemberOffset(mirror::Array::DataOffset(sizeof(int64_t)).Uint32Value() +
                      IndexOf(field_flags) * sizeof(int64_t));
}

ObjPtr<mirror::Object> PrimitivesOf(ObjPtr<mirror::Object> cleanup_domain)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  return jni::DecodeArtField(WellKnownClasses::java_lang_ref_CleanupDomain_primitives)
      ->GetObject(cleanup_domain);
}

// In a slot of statics null says that the run has set nothing, and the array itself that it has set
// null or a primitive value, whose bits are in primitives.
void Store(ObjPtr<mirror::Object> cleanup_domain, uint32_t flags, ObjPtr<mirror::Object> value)
    REQUIRES_SHARED(Locks::mutator_lock_) {
  ObjPtr<mirror::ObjectArray<mirror::Object>> statics = StaticsOf(cleanup_domain);
  statics->SetFieldObjectVolatile</*kTransactionActive=*/ false>(
      Slot(flags), value == nullptr ? ObjPtr<mirror::Object>(statics) : value);
}

}  // namespace

ObjPtr<mirror::Object> CurrentDomain() {
  Thread* self = Thread::Current();
  ObjPtr<mirror::Object> domain = self->GetRunDomain();
  return domain == nullptr || UNLIKELY(IsInSharedInitializer(self)) ? nullptr : domain;
}

void MarkFields(ObjPtr<mirror::Class> klass) {
  static std::atomic<uint32_t> count(0);
  const dex::ClassDef* class_def = klass->GetClassDef();
  if (class_def == nullptr || klass->NumStaticFields() == 0) {
    return;
  }
  annotations::VisitFieldsWithAnnotation(
      klass->GetDexFile(),
      *class_def,
      "Ljava/lang/ref/AppStatic;",
      [&](uint32_t field_index) REQUIRES_SHARED(Locks::mutator_lock_) {
        ArtField* field = nullptr;
        for (ArtField& f : klass->GetSFields()) {
          if (f.GetDexFieldIndex() == field_index) {
            field = &f;
          }
        }
        CHECK(field != nullptr) << "@AppStatic on an instance field of " << klass->PrettyClass();
        const uint32_t flags = field->GetAccessFlags();
        CHECK((flags & kAccPublic) == 0 || (flags & kAccFinal) != 0)
            << "@AppStatic on " << field->PrettyField() << ", which every app can write to";
        const uint32_t index = count.fetch_add(1);
        CHECK_LT(index, kMaxFields) << "too many @AppStatic fields: " << field->PrettyField();
        field->SetAccessFlags(flags | kAccVolatile | kAccAppStatic |
                              ((flags & kAccVolatile) != 0 ? kAccAppStaticWasVolatile : 0) |
                              (index << kAccAppStaticIndexShift));
      });
}

uint32_t DeclaredFlags(uint32_t access_flags) {
  return access_flags & ~(kAccAppStaticBits |
                          ((access_flags & kAccAppStaticWasVolatile) != 0 ? 0 : kAccVolatile));
}

ObjPtr<mirror::Object> GetObject(ArtField* field) {
  if (ObjPtr<mirror::Object> holder = HolderInUse(); holder != nullptr) {
    ObjPtr<mirror::ObjectArray<mirror::Object>> statics = StaticsOf(holder);
    ObjPtr<mirror::Object> own =
        statics->GetFieldObjectVolatile<mirror::Object>(Slot(field->GetAccessFlags()));
    if (own != nullptr) {
      return UNLIKELY(own == statics) ? nullptr : own;
    }
  }
  return GetForVm(field);
}

uint64_t GetPrimitive(ArtField* field) {
  const uint32_t flags = field->GetAccessFlags();
  if (ObjPtr<mirror::Object> holder = HolderInUse();
      holder != nullptr &&
      StaticsOf(holder)->GetFieldObjectVolatile<mirror::Object>(Slot(flags)) != nullptr) {
    return PrimitivesOf(holder)->GetField64Volatile(BitsOffset(flags));
  }
  ObjPtr<mirror::Class> klass = field->GetDeclaringClass();
  const MemberOffset offset = field->GetOffset();
  switch (Primitive::ComponentSize(field->GetTypeAsPrimitiveType())) {
    case 1: return klass->GetFieldByteVolatile(offset);
    case 2: return klass->GetFieldCharVolatile(offset);
    case 4: return klass->GetField32Volatile(offset);
    default: return klass->GetField64Volatile(offset);
  }
}

void SetObject(ArtField* field, ObjPtr<mirror::Object> value) {
  if (ObjPtr<mirror::Object> holder = HolderInUse(); holder != nullptr) {
    Store(holder, field->GetAccessFlags(), value);
  } else {
    SetForVm(field, value);
  }
}

void SetPrimitive(ArtField* field, uint64_t bits) {
  if (ObjPtr<mirror::Object> holder = HolderInUse(); holder != nullptr) {
    const uint32_t flags = field->GetAccessFlags();
    PrimitivesOf(holder)->SetField64Volatile</*kTransactionActive=*/ false>(BitsOffset(flags), bits);
    Store(holder, flags, nullptr);
    return;
  }
  ObjPtr<mirror::Class> klass = field->GetDeclaringClass();
  const MemberOffset offset = field->GetOffset();
  switch (Primitive::ComponentSize(field->GetTypeAsPrimitiveType())) {
    case 1: klass->SetFieldByteVolatile</*kTransactionActive=*/ false>(offset, bits); break;
    case 2: klass->SetFieldCharVolatile</*kTransactionActive=*/ false>(offset, bits); break;
    case 4: klass->SetField32Volatile</*kTransactionActive=*/ false>(offset, bits); break;
    default: klass->SetField64Volatile</*kTransactionActive=*/ false>(offset, bits); break;
  }
}

void Read(ArtField* field, JValue* value) {
  ObjPtr<mirror::Class> klass = field->GetDeclaringClass();
  switch (field->GetTypeAsPrimitiveType()) {
    case Primitive::kPrimBoolean: value->SetZ(field->GetBoolean(klass)); break;
    case Primitive::kPrimByte: value->SetB(field->GetByte(klass)); break;
    case Primitive::kPrimChar: value->SetC(field->GetChar(klass)); break;
    case Primitive::kPrimShort: value->SetS(field->GetShort(klass)); break;
    case Primitive::kPrimInt:
    case Primitive::kPrimFloat: value->SetI(field->Get32(klass)); break;
    case Primitive::kPrimLong:
    case Primitive::kPrimDouble: value->SetJ(field->Get64(klass)); break;
    case Primitive::kPrimNot: value->SetL(field->GetObj(klass)); break;
    case Primitive::kPrimVoid: LOG(FATAL) << field->PrettyField(); UNREACHABLE();
  }
}

void Write(ArtField* field, const JValue& value) {
  ObjPtr<mirror::Class> klass = field->GetDeclaringClass();
  switch (field->GetTypeAsPrimitiveType()) {
    case Primitive::kPrimBoolean: field->SetBoolean<false>(klass, value.GetZ()); break;
    case Primitive::kPrimByte: field->SetByte<false>(klass, value.GetB()); break;
    case Primitive::kPrimChar: field->SetChar<false>(klass, value.GetC()); break;
    case Primitive::kPrimShort: field->SetShort<false>(klass, value.GetS()); break;
    case Primitive::kPrimInt:
    case Primitive::kPrimFloat: field->Set32<false>(klass, value.GetI()); break;
    case Primitive::kPrimLong:
    case Primitive::kPrimDouble: field->Set64<false>(klass, value.GetJ()); break;
    case Primitive::kPrimNot: field->SetObj<false>(klass, value.GetL()); break;
    case Primitive::kPrimVoid: LOG(FATAL) << field->PrettyField(); UNREACHABLE();
  }
}

void SetFor(ObjPtr<mirror::Object> cleanup_domain, ArtField* field, ObjPtr<mirror::Object> value) {
  CHECK(field->IsAppStatic()) << field->PrettyField();
  Store(cleanup_domain, field->GetAccessFlags(), value);
}

ObjPtr<mirror::Object> GetForVm(ArtField* field) {
  return field->GetDeclaringClass()->GetFieldObjectVolatile<mirror::Object>(field->GetOffset());
}

void SetForVm(ArtField* field, ObjPtr<mirror::Object> value) {
  field->GetDeclaringClass()->SetFieldObjectVolatile</*kTransactionActive=*/ false>(
      field->GetOffset(), value);
}

}  // namespace app_static
}  // namespace art
