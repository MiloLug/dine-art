// SPDX-License-Identifier: MIT
#ifndef BIONIC_TRANSLATION_LINKER_DLFCN_H_
#define BIONIC_TRANSLATION_LINKER_DLFCN_H_

// RTLD_NOW has one value in Android's 64-bit ABI, glibc and Apple's libc.
#include <dlfcn.h>

#ifdef __APPLE__

#define bionic_dlopen dlopen
#define bionic_dlsym dlsym
#define bionic_dlclose dlclose
#define bionic_dlerror dlerror

#else

#ifdef __cplusplus
extern "C" {
#endif

// libdl_bio's loader for Android's libraries: dlopen(3), dlsym(3), dlclose(3) and dlerror(3).
void* bionic_dlopen(const char* filename, int flags);
void* bionic_dlsym(void* handle, const char* symbol);
int bionic_dlclose(void* handle);
const char* bionic_dlerror(void);

#ifdef __cplusplus
}
#endif

#endif  // __APPLE__

#endif  // BIONIC_TRANSLATION_LINKER_DLFCN_H_
