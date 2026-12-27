/* SPDX-License-Identifier: MIT */
#include "app_failure.h"

#include <atomic>
#include <sstream>

#include "app_stop.h"
#include "base/logging.h"
#include "runtime-inl.h"
#include "thread-current-inl.h"

namespace art {
namespace app_failure {

namespace {

std::atomic<art_failure_hook> gHook{nullptr};

}  // namespace

bool Survives(Thread* self) {
  return self != nullptr && (gHook.load() != nullptr || self->ReadFlag(kStopping));
}

void Fail(Thread* self, art_failure kind, const std::string& message, const std::string& more) {
  DCHECK_EQ(self, Thread::Current());
  std::string name;
  self->GetThreadName(name);
  // A thread of no app that cleans up after a run is marked too, and it goes on.
  if (self->ReadFlag(kStopping) && (self->GetEmbedderTag() != nullptr || gHook.load() == nullptr)) {
    LOG(ERROR) << "Ignored on thread " << name << ", which is ending: " << message;
    return;
  }
  std::ostringstream details;
  details << message << "\n" << more;
  self->DumpJavaStack(details, /*check_suspended=*/ false, /*dump_locks=*/ false);
  void* tag = self->GetEmbedderTag();
  LOG(ERROR) << (tag != nullptr ? "Ends the app of thread " : "On thread ") << name
             << (tag != nullptr ? ": " : ", which is of no app: ") << details.str();
  if (tag != nullptr) {
    app_stop::MarkCurrentThread(self);
  }
  gHook.load()(kind, tag, name.c_str(), message.substr(0, message.find('\n')).c_str(),
               details.str().c_str());
}

}  // namespace app_failure
}  // namespace art

extern "C" bool art_set_failure_hook(art_failure_hook hook) {
  art::Runtime* runtime = art::Runtime::Current();
  if (!runtime->IsOneProcess()) {
    return false;
  }
  // Here and not in Fail, whose caller may hold locks that rank below the one this takes.
  runtime->SetAsyncExceptionsThrown();
  art::app_failure::gHook.store(hook);
  return true;
}
