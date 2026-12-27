/* SPDX-License-Identifier: MIT */
// ART's own errors that end one app's run instead of the process (art_set_failure_hook).
#ifndef ART_RUNTIME_APP_FAILURE_H_
#define ART_RUNTIME_APP_FAILURE_H_

#include <string>

#include "art_embedder.h"
#include "base/locks.h"
#include "base/macros.h"

namespace art {

class Thread;

namespace app_failure {

// Whether an error on self doesn't end the process: the embedder takes it, or self is of a run that
// has ended.
bool Survives(Thread* self);

// Reports the error of the calling thread and marks a thread of an app to stop. Only for errors that
// Survives has answered for; the caller then returns what stands for a failure. The message's first
// line is the summary, more follows it in the details. The thread may hold locks above its wait
// mutex, and nothing here waits.
void Fail(Thread* self, art_failure kind, const std::string& message, const std::string& more)
    REQUIRES_SHARED(Locks::mutator_lock_);

}  // namespace app_failure
}  // namespace art

#endif  // ART_RUNTIME_APP_FAILURE_H_
