# SPDX-License-Identifier: MIT

LOCAL_PATH := $(call my-dir)

# BoringSSL's static libraries and headers, apart from the system's OpenSSL, which has the same names.
boringssl := $(____PREFIX)/boringssl

ifeq ($(HOST_OS),linux)

conscrypt_gen := $(HOST_OUT_COMMON_INTERMEDIATES)/conscrypt_gen
conscrypt_constants := $(conscrypt_gen)/org/conscrypt/NativeConstants.java
conscrypt_blocklist := $(conscrypt_gen)/org/conscrypt/StaticBlocklist.java
conscrypt_constants_src := $(LOCAL_PATH)/constants/src/gen/cpp/generate_constants.cc
conscrypt_blocklist_src := $(addprefix $(LOCAL_PATH)/constants/src/gen/java/,generate_blocklist.awk cert_verify_proc_blocklist.inc)

$(conscrypt_constants): $(conscrypt_constants_src) $(boringssl)/lib/libcrypto.a
	@mkdir -p $(dir $@)
	$(hide) $(CXX) -std=c++17 -I$(boringssl)/include $< -o $(conscrypt_gen)/generate_constants
	$(hide) $(conscrypt_gen)/generate_constants org.conscrypt > $@.tmp && mv $@.tmp $@

$(conscrypt_blocklist): $(conscrypt_blocklist_src)
	@mkdir -p $(dir $@)
	$(hide) awk -v package=org.conscrypt -f $^ > $@.tmp && mv $@.tmp $@

include $(CLEAR_VARS)
LOCAL_MODULE := conscrypt-hostdex
LOCAL_MODULE_TAGS := optional
# StatsLogImpl: unused here (Platform.getStatsLog), and its initializer starts a thread for good.
LOCAL_SRC_FILES := $(filter-out %/metrics/StatsLogImpl.java, \
  $(call all-java-files-under,common/src/main/java platform/src/main/java publicapi/src/main/java))
LOCAL_GENERATED_SOURCES := $(conscrypt_constants) $(conscrypt_blocklist)
LOCAL_JARJAR_RULES := $(LOCAL_PATH)/jarjar-rules.txt
LOCAL_REQUIRED_MODULES := libjavacrypto
LOCAL_ADDITIONAL_DEPENDENCIES := $(LOCAL_PATH)/Android.mk
include $(BUILD_HOST_DALVIK_JAVA_LIBRARY)

endif

include $(CLEAR_VARS)
LOCAL_MODULE := libjavacrypto
LOCAL_MODULE_TAGS := optional
LOCAL_CPP_EXTENSION := .cc
LOCAL_SRC_FILES := $(call all-named-files-under,*.cc,common/src/jni/main/cpp)
LOCAL_C_INCLUDES := $(LOCAL_PATH)/common/src/jni/main/include $(boringssl)/include libnativehelper/include
# ANDROID: libcore's FileDescriptor, not the JDK's
LOCAL_CFLAGS := -DANDROID -DJNI_JARJAR_PREFIX=com/android/ -fvisibility=hidden -Wno-unused-parameter
LOCAL_SHARED_LIBRARIES := liblog libnativehelper
ifeq ($(HOST_OS),darwin)
# the app links every JNI library, so JNI_OnLoad gets the JEP 178 name
LOCAL_CFLAGS += -DJNI_OnLoad=JNI_OnLoad_javacrypto
LOCAL_SRC_FILES += platform/src/jni/ios/sec_trust.m
else
# hidden, so that a system OpenSSL in the process keeps its own symbols
LOCAL_LDFLAGS := -Wl,--exclude-libs,ALL -Wl,-Bsymbolic
LOCAL_LDLIBS := $(boringssl)/lib/libssl.a $(boringssl)/lib/libcrypto.a -lpthread
endif
LOCAL_ADDITIONAL_DEPENDENCIES := $(LOCAL_PATH)/Android.mk
include $(BUILD_HOST_SHARED_LIBRARY)
