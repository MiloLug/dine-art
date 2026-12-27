/* SPDX-License-Identifier: MIT */
/* For the tests of app_failure.h alone, as app_stop_check.h. */
#ifndef ART_RUNTIME_APP_FAILURE_CHECK_H_
#define ART_RUNTIME_APP_FAILURE_CHECK_H_

#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The live global or weak global JNI references that count for the run with this tag. -1 in a VM
 * that doesn't count. */
long art_count_app_references(void *tag, bool weak);

#ifdef __cplusplus
}
#endif

#endif
