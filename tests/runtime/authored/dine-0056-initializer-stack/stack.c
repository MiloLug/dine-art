// SPDX-License-Identifier: MIT
// How much stack a call used, and forks of the VM.
#define _GNU_SOURCE
#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <string.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define PAINT 0x5ca1ab1e5ca1ab1eull

static __thread uint64_t *low, *painted;

static uint64_t *lowest(void) {
	pthread_attr_t attr;
	void *base;
	size_t size, guard;
	pthread_getattr_np(pthread_self(), &attr);
	pthread_attr_getstack(&attr, &base, &size);
	pthread_attr_getguardsize(&attr, &guard);
	pthread_attr_destroy(&attr);
	return (uint64_t *)((char *)base + guard);
}

// Marks the stack below the caller.
__attribute__((noinline)) JNIEXPORT void JNICALL Java_Main_paint(JNIEnv *env, jclass cls) {
	if (!low) low = lowest();
	painted = (uint64_t *)(((uintptr_t)__builtin_frame_address(0) - 1024) & ~7ul);
	for (volatile uint64_t *p = low; p < painted; p++) *p = PAINT;
}

// The bytes of it that were written since.
JNIEXPORT jint JNICALL Java_Main_used(JNIEnv *env, jclass cls) {
	volatile uint64_t *p = low;
	while (p < painted && *p == PAINT) p++;
	return (jint)((char *)painted - (char *)p);
}

// 0 in the child, which ends with leave(); in the parent 1 once it has ended, 2 if it crashed, 3 after that many seconds.
JNIEXPORT jint JNICALL Java_Main_fork(JNIEnv *env, jclass cls, jint seconds) {
	pid_t pid = fork();
	if (pid == 0) return 0;
	struct timespec step = {0, 200000};
	int status;
	for (int n = 0; n < seconds * 5000; n++) {
		if (waitpid(pid, &status, WNOHANG) == pid) return status == 0 ? 1 : 2;
		nanosleep(&step, 0);
	}
	kill(pid, SIGKILL);
	waitpid(pid, &status, 0);
	return 3;
}

JNIEXPORT void JNICALL Java_Main_leave(JNIEnv *env, jclass cls, jstring line) {
	const char *s = (*env)->GetStringUTFChars(env, line, 0);
	if (write(1, s, strlen(s)) < 0) _exit(1);
	_exit(0);
}
