# dine-art

ART, Android's runtime, and libcore, its Java class library, built without the rest of Android: for x86-64
Linux with glibc and for arm64 iOS. It has a makefile of its own and carries the parts of AOSP that ART needs.

dine-art is a part of the dine superproject, whose goal is to run Android apps on an iPhone. It is checked out
there as the submodule `dine-art/`, and built and tested from there with `tools/dine`. The runtime runs the
bytecode; the `android.*` framework is in the sibling fork `dine-atl`. If you found this repo alone, get the
superproject first: two libraries that the build links come from there. Links that start with `../` lead into
it:

- [`../README.md`](../README.md): layout, all commands, the debug server.
- [`../docs/first-run.md`](../docs/first-run.md): packages and setup on a new PC; section 8 is the Linux
  build.
- [`../notes/art-findings.md`](../notes/art-findings.md): how ART is configured for iOS, and why.
- [`../notes/decisions.md`](../notes/decisions.md): which Android versions the parts come from, and other
  choices.
- [`../notes/bug-tracker.md`](../notes/bug-tracker.md): open defects.

It is a fork of [art_standalone](https://gitlab.com/android_translation_layer/art_standalone), the ART of the
Linux project android_translation_layer.

## What is in it

ART is Android 10's (`android-security-10.0.0_r75`); libcore is older, from Android 8.1 and 9. On iOS an app
may not make code at run time, so there ART only interprets.

| Folder | Has |
|---|---|
| `art/` | the runtime, its compiler and tools (`dalvikvm`, `dex2oat`) |
| `libcore/` | the Java class library and its native code |
| `external/` | libraries that libcore and ART use: Conscrypt, Bouncy Castle, OkHttp, ICU, fdlibm, libunwind, JUnit and others |
| `libandroidfw/` | the parser of APK resources, with a C API for dine-atl (`androidfw_c_api.h`) |
| `libbase/`, `libnativehelper/`, `libziparchive/`, `incfs/`, `system/core/` | Android's base libraries, among them liblog |
| `adb/` | `adbd`, which has a make target of its own |
| `bionic/` | the allocator dlmalloc, from Android's C library |
| `bionic_translation/` | only the header of the shim linker's `dl` functions, `linker/dlfcn.h`; the library comes from a build of its own ("Build") |
| `prebuilts/` | files that the build uses as they are |
| `build/` | AOSP's make-based build system |
| `tests/runtime/` | the runtime suite: which tests run, our own tests, the expected results |

`art/runtime/art_embedder.h` is the C interface for a program that has the VM inside: dine-atl and the app
Dine use it. [`external/conscrypt/README.dine.md`](external/conscrypt/README.dine.md) is about TLS.

`external/icu` is ICU4J 58.2 with time zone data 2026f;
[`external/icu/README.dine.md`](external/icu/README.dine.md) has its source and the steps of an update. Time
zones come from this data alone: no tzdata file is built, installed or read.

## Build

In the superproject's root:

```sh
tools/dine linux build art      # Linux, with gcc; installs to out/linux/prefix
tools/dine ios build-art        # iOS, with clang; static archives in out/ios
```

Both build inside this folder, in `out/`, which grows to about 2 GB. The Linux build links BoringSSL, which
the `art` stage builds first, and `bionic_translation`, which is a stage of its own:
`tools/dine linux build bionic` comes before it. The iOS build takes the Java classes from the Linux one, so
Linux comes first.

What the Linux build installs under the prefix:

| Path | Is |
|---|---|
| `bin/dalvikvm`, `bin/dex2oat` | a VM for the command line; the compiler |
| `lib/art/` | the runtime's libraries |
| `lib/java/dex/art/` | the class library as dex, for the VM; its native libraries in `natives/` |
| `lib/java/*_classes.jar` | the same as class files, for `javac` |
| `include/`, `lib/pkgconfig/art-standalone.pc` | what dine-atl builds against |

### Make by itself

`tools/dine` calls `make` here with these variables:

| Variable | Is |
|---|---|
| `____PREFIX` | the prefix to install to, `/usr/local` by default |
| `____LIBDIR` | the folder for libraries under the prefix: `lib`. Without it the makefile takes the distribution's: `lib`, `lib64` or `lib/<triplet>` |
| `____TARGET` | `ios` for the iOS build; empty for Linux |
| `____IOS_SDK`, `____IOS_MIN` | the SDK's path and the oldest iOS version |

The makefile also takes `____BINDIR` and `____INCLUDEDIR`, the folders for programs and headers under the
prefix. Their defaults are `bin` and `include`.

`____art_all` is the default target, `install` copies the result; for iOS they are `____art_ios_all` and
`install-ios`. The scripts with the full command lines are `tools/libexec/build-linux-stack.sh` and
`tools/libexec/build-ios-art.sh` in the superproject.

**After a change of compiler flags in an `.mk` file, delete the module's intermediates:** make doesn't notice
it. They are the module's folders under `out/host/*/obj` and `out/host/*/gen`; the second has generated
headers such as `asm_defines.h`.

## Test

In the superproject's root:

```sh
tools/dine test runtime                 # AOSP's run-tests and our own, on Linux
tools/dine test runtime -f '^00[0-9]-'  # some of them
tools/dine test runtime --ios           # on an iPhone
```

The first run downloads AOSP's tests. [`tests/runtime/README.md`](tests/runtime/README.md) says what is in the
suite and how its results are graded. dine-atl's suites run on this ART too, so run them after a change that
an app may notice.

## License

Code that Lia Va wrote for this fork, or that was written for it in clean rooms, is under the MIT license
(`LICENSE-MIT.txt`). It also covers Lia Va's edits inside files under another license, OpenJDK's too; the file as a
whole keeps its license. A file that is wholly ours says so in its first lines: `SPDX-License-Identifier: MIT`.
Nobody with legal training has reviewed this.

Code by others keeps the license its header or its folder's `NOTICE` or `MODULE_LICENSE_*` file
states:

- AOSP code and the third-party libraries under `external/`: as their files state;
- the time zone data in `external/icu/`: the Unicode License V3 (`external/icu/LICENSE.icu-data`);
- OpenJDK code (`libcore/ojluni/src`, `art/openjdkjvm`, `art/openjdkjvmti`): the GNU GPL version 2
  with the Classpath exception; most tests under `libcore/ojluni/src/test` are under the GPL
  version 2 without the exception, as each header states;
- art_standalone's edits to AOSP and OpenJDK files, and the build files it added, state no license.

A build that links GPL code without the Classpath exception is under the GPL as a whole.
