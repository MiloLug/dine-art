# SPDX-License-Identifier: MIT
#
# Builds ART, libcore and what they need with AOSP's build system (build/core), and installs them.
# The first target is the default one.

# Read by build/core.
ANDROID_COMPILE_WITH_JACK := false
LOCAL_MULTILIB := none
WITHOUT_CLANG := true
WITHOUT_LIBCOMPILER_RT := true

# "ios" builds static archives. It needs ____IOS_SDK and ____IOS_MIN too
# (build/core/combo/HOST_darwin-arm64.mk) and takes third-party headers from ____PREFIX/include.
____TARGET ?=
____PREFIX ?= /usr/local
____BINDIR ?= bin
____INCLUDEDIR ?= include
__VERSION ?= 0.0.0

# Debian has lib/<triplet>, Fedora a real lib64, Arch only a link of that name.
ifndef ____LIBDIR
  multiarch := $(shell $(CC) -print-multiarch 2>/dev/null)
  ifneq ($(and $(multiarch),$(wildcard /usr/lib/$(multiarch))),)
    ____LIBDIR := lib/$(multiarch)
  else
    ____LIBDIR := $(shell [ "$$(getconf LONG_BIT)" = 64 ] && [ -d /usr/lib64 ] && [ ! -L /usr/lib64 ] && echo lib64 || echo lib)
  endif
endif

# Below ____LIBDIR.
art_dir := art
dex_dir := java/dex/art
natives_dir := $(dex_dir)/natives

# build/core pastes these into link commands: the quotes keep $ORIGIN from the shell.
__RPATH_BIN := '$$ORIGIN/../$(____LIBDIR)/$(art_dir):$$ORIGIN/../$(____LIBDIR)/$(natives_dir)'
__RPATH_LIB := '$$ORIGIN'

boot_jars := apache-xml apachehttp bouncycastle conscrypt core-libart core-oj okhttp
test_boot_jars := core-junit hamcrest junit-runner
# dine-atl and tests compile against their undexed classes.
classes_jars := apachehttp bouncycastle conscrypt core-all core-junit junit-runner okhttp

jni_libs := libjavacore libjavacrypto libnativehelper libopenjdk libopenjdkjvm
runtime_libs := libandroidfw libart libartbase libartpalette libbacktrace libbase libcutils \
  libdexfile liblog libnativebridge libprofile libsigchain libutils libziparchive
linux_runtime_libs := libart-compiler libart-dexlayout libunwind
# Static-library modules that an iOS app links itself.
ios_static_libs := libelffile libfdlibm

android_headers := asset_manager.h asset_manager_jni.h bitmap.h configuration.h input.h keycodes.h \
  looper.h sensor.h trace.h

host_out := out/host/linux-x86
host_java := out/host/common/obj/JAVA_LIBRARIES
ios_obj := out/host/darwin-x86/obj

hostdex_jars = $(patsubst %,$(host_out)/framework/%-hostdex.jar,$(1))

# build/core has rules for exactly these relative paths.
ios_archives := \
  $(patsubst %,$(ios_obj)/lib/%.a,$(jni_libs) $(runtime_libs)) \
  $(foreach lib,$(ios_static_libs),$(ios_obj)/STATIC_LIBRARIES/$(lib)_intermediates/$(lib).a)

prefix_bin := $(____PREFIX)/$(____BINDIR)
prefix_lib := $(____PREFIX)/$(____LIBDIR)
prefix_include := $(____PREFIX)/$(____INCLUDEDIR)
prefix_share := $(____PREFIX)/share

.PHONY: ____art_all ____art_ios_all install install_adbd install-ios

____art_all: art dalvikvm dex2oat libandroidfw libcore libjavacore libopenjdk libopenjdkjvm \
  $(addsuffix -hostdex,$(boot_jars) $(test_boot_jars)) art-standalone.pc

____art_ios_all: $(ios_archives)

# FORCE: the variables may differ from the last run's.
art-standalone.pc: art-standalone.pc.in FORCE
	sed -e 's|@PREFIX@|$(abspath $(____PREFIX))|' -e 's|@LIBDIR@|$(____LIBDIR)|' \
	  -e 's|@INCLUDEDIR@|$(____INCLUDEDIR)|' -e 's|@VERSION@|$(__VERSION)|' $< > $@

# No prerequisites, so that another user can install what is built. mkdir -p, not install -d: that
# one sets the mode of a folder that exists.
install:
	mkdir -p $(prefix_bin) $(prefix_lib)/$(art_dir) $(prefix_lib)/$(natives_dir) $(prefix_lib)/pkgconfig \
	  $(addprefix $(prefix_include)/,android android-base androidfw)
	install $(patsubst %,$(host_out)/lib64/%.so,$(jni_libs)) $(prefix_lib)/$(natives_dir)
	install $(patsubst %,$(host_out)/lib64/%.so,$(runtime_libs) $(linux_runtime_libs)) $(prefix_lib)/$(art_dir)
	install $(host_out)/bin/dex2oat $(prefix_bin)
# One of the two can be a link to the other.
	for vm in $(host_out)/bin/dalvikvm $(host_out)/bin/dalvikvm64; do \
	  if [ -f $$vm ] && [ ! -L $$vm ]; then install $$vm $(prefix_bin) || exit; fi; \
	done
	install -m 644 $(call hostdex_jars,$(boot_jars) $(test_boot_jars)) $(prefix_lib)/$(dex_dir)
	for jar in $(classes_jars); do \
	  install -m 644 $(host_java)/$$jar-hostdex_intermediates/classes.jar \
	    $(prefix_lib)/java/$${jar}_classes.jar || exit; \
	done
	install -m 644 libandroidfw/include/androidfw/androidfw_c_api.h $(prefix_include)/androidfw
	install -m 644 $(addprefix libandroidfw/include/android/,$(android_headers)) $(prefix_include)/android
	install -m 644 libbase/include/android-base/off64_t.h $(prefix_include)/android-base
	install -m 644 art/runtime/art_embedder.h $(prefix_include)
	install -m 644 art-standalone.pc $(prefix_lib)/pkgconfig

install_adbd:
	mkdir -p $(prefix_bin)
	install $(host_out)/bin/adbd $(prefix_bin)

# The boot jars are the Linux build's.
install-ios:
	mkdir -p $(prefix_lib) $(prefix_include)/androidfw $(prefix_share)/art $(prefix_share)/art-junit
	install -m 644 $(ios_archives) $(prefix_lib)
	install -m 644 libnativehelper/include/nativehelper/jni.h art/runtime/art_embedder.h $(prefix_include)
	install -m 644 libandroidfw/include/androidfw/androidfw_c_api.h $(prefix_include)/androidfw
	install -m 644 $(call hostdex_jars,$(boot_jars)) $(prefix_share)/art
	install -m 644 $(call hostdex_jars,$(test_boot_jars)) $(prefix_share)/art-junit
# An older install put these here.
	rm -f $(patsubst %,$(prefix_share)/art/%-hostdex.jar,$(test_boot_jars))

include build/core/main.mk
