// SPDX-License-Identifier: MIT
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <execinfo.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <unistd.h>

struct start {
	void *(*run)(void *);
	void *arg;
};

static void *held(void *data) {
	struct start start = *(struct start *)data;
	free(data);
	while (access("hold", F_OK) == 0) usleep(1000);
	return start.run(start.arg);
}

int pthread_create(pthread_t *thread, const pthread_attr_t *attr, void *(*run)(void *), void *arg) {
	int (*real)(pthread_t *, const pthread_attr_t *, void *(*)(void *), void *) = dlsym(RTLD_NEXT, "pthread_create");
	if (access("refuse", F_OK) == 0) return EAGAIN;
	struct start *start = malloc(sizeof(*start));
	if (!start) return EAGAIN;
	*start = (struct start){run, arg};
	int error = real(thread, attr, held, start);
	if (error) free(start);
	return error;
}

static int makes_env(void) {
	void *frames[16];
	Dl_info info;
	for (int i = backtrace(frames, 16) - 1; i >= 0; i--)
		if (dladdr(frames[i], &info) && info.dli_sname && strstr(info.dli_sname, "JNIEnvExt")) return 1;
	return 0;
}

static void hold_starter(void) {
	char name[16] = "", held[16] = "";
	FILE *file;
	prctl(PR_GET_NAME, name);
	while (access("hold-starter", F_OK) == 0 && (file = fopen("hold-starter", "r"))) {
		size_t size = fread(held, 1, sizeof(held) - 1, file);
		fclose(file);
		held[size] = 0;
		if (strcmp(name, held) != 0 || !makes_env()) return;
		usleep(1000);
	}
}

// Thread.start's native part maps memory for the new thread's JNIEnv, between its two looks at the run's end.
void *mmap64(void *at, size_t size, int prot, int flags, int fd, off64_t offset) {
	void *(*real)(void *, size_t, int, int, int, off64_t) = dlsym(RTLD_NEXT, "mmap64");
	hold_starter();
	return real(at, size, prot, flags, fd, offset);
}
