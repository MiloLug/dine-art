# this Makefile is not supposed to be edited, but our use for it is somewhat different from google's use for it
# we only care about compiling art and it's dependencies, while the build system is meant to compile the whole AOSP

# we use four underscores for things only used by this Makefile,
# and two underscores for configuration variables we added and which
# we are defining here
# no underscores are used by preexising configuration variables which
# we set here as well

____TOPDIR := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))

# override this as appropriate for packaging
____PREFIX ?= /usr/local# sane default
____BINDIR ?= bin# probably fine for most distros
____LIBDIR ?= $(shell (ld --verbose | grep SEARCH_DIR | grep -oE "/usr/lib([^\"]*)" || echo /usr/lib) | head -n 1 | cut -c 6-)
____INCLUDEDIR ?= include# probably fine for most distros

____INSTALL_BINDIR = $(____PREFIX)/$(____BINDIR)
____INSTALL_LIBDIR = $(____PREFIX)/$(____LIBDIR)
____INSTALL_INCLUDEDIR = $(____PREFIX)/$(____INCLUDEDIR)

____dalvikvm_bin_32 := $(____TOPDIR)/out/host/linux-x86/bin/dalvikvm
____dalvikvm_bin_64 := $(____TOPDIR)/out/host/linux-x86/bin/dalvikvm64

# while this *looks* portable, do note that ____LIBDIR is still distro specific
__RPATH_BIN := \$${ORIGIN}/../$(____LIBDIR)/art/:\$${ORIGIN}/../$(____LIBDIR)/java/dex/art/natives
__RPATH_LIB := \$${ORIGIN}

__VERSION ?= 0.0.0

# Jack compiler was google's first attempt at a solution for desugaring Java 8 and newer bytecode into bytecode compatible with older dex file formats.
# Thankfully, google realized that this was a bad idea, and in a typical google fashion, axed the project.
# They experimented with other approaches, but currently (2024) the way to do this is to use d8/r8 instead of dx;
# Lambdas were never fully implemented, instead relying on desugaring to remove the need for implementing
# LamdaMetafactory, so desugaring is now mandatory.
ANDROID_COMPILE_WITH_JACK := false
# build only for one architecture at a time, like any sane build system does
# note that this is localy overwritten in some places, but in all the places where they seemed to do something the overrides were removed
LOCAL_MULTILIB := none
# only the gcc build was cleaned up and tested to work; if you want to build with clang,
# rather than just setting this to false you should probably make the gcc path generic to both
# compilers (bonus points for pruning dead Makefile code)
WITHOUT_CLANG := true
# no idea what this is, but it's not present in our somewhat lean source tree and it's clearly not needed
WITHOUT_LIBCOMPILER_RT := true

default: ____art_all

____art_all: dalvikvm art dex2oat libjavacore libcore libopenjdk libopenjdkjvm core-libart-hostdex core-oj-hostdex apachehttp-hostdex apache-xml-hostdex hamcrest-hostdex core-junit-hostdex junit-runner-hostdex bouncycastle-hostdex wolfssljni-hostdex okhttp-hostdex libandroidfw art-standalone.pc

# The dexed boot classpath, architecture-independent; only the Linux build makes it.
____boot_jars := $(addprefix $(____TOPDIR)/out/host/linux-x86/framework/,$(addsuffix -hostdex.jar, \
                   apachehttp apache-xml bouncycastle core-junit core-libart core-oj hamcrest \
                   junit-runner okhttp wolfssljni))
# On the default boot classpath for ART's own tests; Dine bundles them in dev builds only.
____junit_jars := $(filter %/core-junit-hostdex.jar %/hamcrest-hostdex.jar %/junit-runner-hostdex.jar,$(____boot_jars))

# ____TARGET=ios: the runtime and the libcore natives as static arm64-apple-ios archives. The Java
# side is architecture-independent and comes from the Linux build.
____ios_obj := out/host/darwin-x86/obj
____ios_libs := $(addprefix $(____ios_obj)/lib/,$(addsuffix .a,libart libartbase libdexfile libprofile \
                  libartpalette libsigchain libopenjdkjvm libnativebridge libnativehelper libziparchive \
                  libbase liblog libbacktrace libjavacore libopenjdk libandroidfw libutils libcutils \
                  libwolfssljni)) \
                $(____ios_obj)/STATIC_LIBRARIES/libelffile_intermediates/libelffile.a \
                $(____ios_obj)/STATIC_LIBRARIES/libfdlibm_intermediates/libfdlibm.a

____art_ios_all: $(____ios_libs)

install-ios:
	install -m644 -Dt $(____INSTALL_LIBDIR) $(____ios_libs)
	install -m644 -Dt $(____INSTALL_INCLUDEDIR) $(____TOPDIR)/libnativehelper/include/nativehelper/jni.h
	install -m644 -Dt $(____INSTALL_INCLUDEDIR)/androidfw $(____TOPDIR)/libandroidfw/include/androidfw/androidfw_c_api.h
	install -m644 -Dt $(____INSTALL_INCLUDEDIR) $(____TOPDIR)/art/runtime/art_embedder.h
	rm -rf $(addprefix $(____PREFIX)/share/art/,$(notdir $(____junit_jars))) $(____PREFIX)/share/art-junit
	install -m644 -Dt $(____PREFIX)/share/art $(filter-out $(____junit_jars),$(____boot_jars))
	install -m644 -Dt $(____PREFIX)/share/art-junit $(____junit_jars)

art-standalone.pc: art-standalone.pc.in
	sed -e 's|@prefix@|$(____PREFIX)|g' \
	    -e 's|@libdir@|$(____LIBDIR)|g' \
	    -e 's|@includedir@|$(____INCLUDEDIR)|g' \
	    -e 's|@version@|$(__VERSION)|g' \
	    $< > $@

install:
# this is a JNI library, so it belongs next to it's java counterpart
# TODO: libwolfssljni.so from distro wolfssl package should presumably work, so assuming it's packaged for use with OpenJDK, we could just symlink it here
	install -Dt $(____INSTALL_LIBDIR)/java/dex/art/natives/ $(____TOPDIR)/out/host/linux-x86/lib64/libjavacore.so \
	                                                        $(____TOPDIR)/out/host/linux-x86/lib64/libnativehelper.so \
	                                                        $(____TOPDIR)/out/host/linux-x86/lib64/libopenjdk.so \
	                                                        $(____TOPDIR)/out/host/linux-x86/lib64/libopenjdkjvm.so \
	                                                        $(____TOPDIR)/out/host/linux-x86/lib64/libwolfssljni.so
#
# these are mostly internal libs which there's no point in versioning because they don't have any kind of stable ABI - so we just shove them in art/ namespace
# even the libunwind is actually a fork of libunwind 1.1 with added stuff that will likely never be upstreamed, especially since google stopped using libunwind
	install -Dt $(____INSTALL_LIBDIR)/art/ $(____TOPDIR)/out/host/linux-x86/lib64/libandroidfw.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libart.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libart-compiler.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libart-dexlayout.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libartbase.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libartpalette.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libbacktrace.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libbase.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libcutils.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libdexfile.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/liblog.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libnativebridge.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libprofile.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libsigchain.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libunwind.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libutils.so \
	                                       $(____TOPDIR)/out/host/linux-x86/lib64/libziparchive.so
#
# note: `test -f` should install the 32bit binary when it's not a symlink to the 64 bit one
	test -f $(____dalvikvm_bin_32) && test ! -h $(____dalvikvm_bin_32) && install -Dt $(____INSTALL_BINDIR) $(____dalvikvm_bin_32) || true
	test -f $(____dalvikvm_bin_64) && test ! -h $(____dalvikvm_bin_64) && install -Dt $(____INSTALL_BINDIR) $(____dalvikvm_bin_64) || true
	install -Dt $(____INSTALL_BINDIR) $(____TOPDIR)/out/host/linux-x86/bin/dex2oat
#
# the dexed libraries
# packaging note: these are architecture-independent
	install -Dt $(____INSTALL_LIBDIR)/java/dex/art/ $(____boot_jars)
#
# packaging note: this is needed as bootclasspath when compiling android_translation_layer. Can be in -dev package.
	install -D $(____TOPDIR)/out/host/common/obj/JAVA_LIBRARIES/core-all-hostdex_intermediates/classes.jar $(____INSTALL_LIBDIR)/java/core-all_classes.jar
	install -D $(____TOPDIR)/out/host/common/obj/JAVA_LIBRARIES/core-junit-hostdex_intermediates/classes.jar $(____INSTALL_LIBDIR)/java/core-junit_classes.jar
	install -D $(____TOPDIR)/out/host/common/obj/JAVA_LIBRARIES/junit-runner-hostdex_intermediates/classes.jar $(____INSTALL_LIBDIR)/java/junit-runner_classes.jar
#
# our stable C API for libandroidfw, used by ATL
	install -Dt $(____INSTALL_INCLUDEDIR)/androidfw $(____TOPDIR)/libandroidfw/include/androidfw/androidfw_c_api.h
# the NDK headers ATL's libandroid implements, and what they include
	install -m644 -Dt $(____INSTALL_INCLUDEDIR)/android $(addprefix $(____TOPDIR)/libandroidfw/include/android/,asset_manager.h asset_manager_jni.h bitmap.h configuration.h input.h keycodes.h looper.h sensor.h trace.h)
	install -m644 -Dt $(____INSTALL_INCLUDEDIR)/android-base $(____TOPDIR)/libbase/include/android-base/off64_t.h
# the embedder C API (thread tags), used by ATL
	install -m644 -Dt $(____INSTALL_INCLUDEDIR) $(____TOPDIR)/art/runtime/art_embedder.h

	# install pkg-config file
	mkdir -p $(____INSTALL_LIBDIR)/pkgconfig
	install -m644 art-standalone.pc $(____INSTALL_LIBDIR)/pkgconfig/

# TODO: figure out sharing dependencies and have this in a separate repo
install_adbd:
	install -Dt $(____INSTALL_BINDIR) $(____TOPDIR)/out/host/linux-x86/bin/adbd

### DO NOT EDIT THIS FILE ###
include build/core/main.mk
### DO NOT EDIT THIS FILE ###
