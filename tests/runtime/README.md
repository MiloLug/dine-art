<!-- SPDX-License-Identifier: MIT -->
# Runtime tests

AOSP's ART run-tests, run on this tree's `dalvikvm` the way the iPhone will run it: interpreter
only (no JIT), no boot image, no dex2oat (`[run]` in `corpus.toml`). Each test is a small
Java/smali program with an `expected.txt`; it
passes when the VM exits 0 and prints exactly that output (stdout and stderr merged), as in
upstream `run-test`.

This directory is the suite: what to run and what to expect. The engine that fetches, builds,
runs and grades it lives in the dine superproject (`tests/harness/`, see its README), because it
uses dine's build environment.

```sh
# from the dine superproject, after tools/dine linux build art
tools/dine test runtime                       # fetch + build (incremental) + run; exit 1 = regression
tools/dine test runtime -f '^00[0-9]-'        # subset by regex
tools/dine test runtime run                   # rerun existing builds (e.g. after rebuilding ART)
tools/dine test runtime --update-expectations # after a fix: rewrite expectations/, then commit it here
```

On 16 cores: cold (fetch + build all + run) ~5.5 min, warm ~65 to 100 s. Editing `[run]` or
`[timeouts]` doesn't rebuild anything; bumping `[upstream]` rebuilds everything.

## Corpus

- **Upstream:** `art/test` from `android-security-10.0.0_r75`, the tag this tree's ART is
  based on (`corpus.toml`). Fetched as a sparse clone into dine's `out/tests/runtime/upstream/`.
  **Bump the tag in the same commit that moves ART to another AOSP tag**, then rebaseline.
- **Authored:** `authored/<name>/`, same layout as upstream (`src/Main.java`, `expected.txt`,
  `info.txt`, optional `run`/`build`/`check`). Name them `dine-NNNN-<what>`.
  - JNI code includes only `jni.h` and registers its natives in `JNI_OnLoad`. The test's `build`
    compiles it into a `.so` next to the jar, and its `run` puts `${DEX_LOCATION}` on
    `java.library.path` (`dine-0002-jni-args`).
  - A test of ART's embedder API (`art_embedder.h`, `dine-0005-embedder-tag`) also links `-lart`:
    the shim linker that loads the `.so` resolves no libart symbol otherwise.
  - `dine-0022-app-stop`, `dine-0036-app-stop-juc`, `dine-0037-app-pools`, `dine-0038-app-channels`:
    `-Donly=<group>` runs one group of the cases (the calls in `Main.main`); `STOP_LOG=1` prints what
    the stop logs. What an embedder does with runs of apps, `Embedder`, `Probe` and
    `embedder.{h,cc}`, lies in 0022; another test takes them in its `build` and names them in its
    `build-inputs`.
  - What each run of an app has for itself: `dine-0041-app-statics` (values and system properties; `dine-0042-app-statics-one-app`
    is the same program without `-Xone-process`), `dine-0043-app-services` (JDBC, preferences), `dine-0044-app-info`
    (`art_set_app_info`), `dine-0046-app-logging`, `dine-0050-tls-per-app` (default contexts, factories, verifiers,
    sessions and pooled connections, against TLS servers on localhost; `dine-0052-tls-one-app` is its counterpart without
    `-Xone-process`), `dine-0051-providers-per-app` (providers, security properties, certificate caches, signed jars),
    `dine-0053-charsets-per-app` (an app's `CharsetProvider`; `dine-0054-charsets-one-app` without `-Xone-process`),
    `dine-0058-bundles-per-app` (`ResourceBundle`'s cache); `dine-0059-thread-birth`, a run's end while `Thread.start` is
    making a thread of it; `dine-0060-lost-file-lock`, two apps and one locked file;
    `dine-0061-unstarted-thread`, what a failing `Thread.start` leaves its caller.
  - A stack overflow in the first use of a shared class: `dine-0055-initializer-overflow`, every class of the boot jars and the
    ways out of an initializer; `dine-0056-initializer-stack` measures the stack that each boot class needs, in a fork of the VM;
    `dine-0057-initializer-overflow-one-app` is 0055 without `-Xone-process`.
  - What a failure hook (`art_set_failure_hook`) gets: `Failures` and `failures.{h,cc}` in
    `dine-0026-reference-limit`, taken by `dine-0027-jni-errors` and `dine-0028-no-one-process` too.
  - `dine-0033-app-exit`, `dine-0034-app-exit-one-app`, `dine-0035-app-cleanup`: `art_set_app_hooks`
    through `Hooks.java` and `hooks.{h,cc}` of 0033, as in 0032, 0043 and 0046. What ends a process
    runs in a VM of its own (`Hooks.Child`), and so does each group of 0035: `-Donly=<name>` runs one.
  - `dine-0047-daemons-at-exit` keeps each of its VMs' processes for two seconds after `DestroyJavaVM`, so that daemon threads wake.
  - `dine-0048-app-library`: the native library of a loader that is garbage, with `-Xone-process`;
    `dine-0049-library-one-app` is the same program without it.
  - `dine-0024-shared-initializers` says NEW for a boot class whose initializer may call an app:
    its `info.txt` says what to do with one.
  - `dine-0062-released-pages`: what a collection frees leaves the process's memory.
  - `dine-0063-dex-file-closed`: the dex file of a loader that has gone is unmapped, also when an object's finalizer kept a class of it.
  - `dine-0064-owned-by-class`: what shared code keeps about a class goes with the class's app, whichever thread asked and whichever of the app's loaders has it.
  - `dine-0065-ended-run-cleaned`: what an ended run had open, a bound port too, is closed after a collection and `CleanupWorker.awaitCleaned`.
  - A test may carry `expected-<platform>.txt` beside `expected.txt` (`linux-x86_64`, `ios-arm64`),
    which that platform grades against instead: a platform library's own messages are expected
    output there. The test adapts; the library isn't changed for it.

Current result (2026-12-29, 906 tests, with `--network`): **642 pass**, 20 expected failures, 244 skipped
(130 jvmti, 100 need libarttest, 14 custom run scripts).

## On the phone

`corpus.toml`'s `[ios]` list is what Dine's dev build bundles (as `dev/<test>.jar`, with its `-ex.jar` if it has one)
and what `tools/dine test runtime --ios` runs, after `tools/dine ios run`: 0001 to 0004, 0006, 0008, 0010, 0011,
0013 to 0015, 0017 to 0019, 0022, 0023, 0029 to 0032, 0036, 0037, 0040, 0041, 0043 to 0046, 0050, 0051, 0053, 0055, 0058, 0060 to 0062, 0064 and 0065 (0003 and 0017 only with `--network`).
Each test runs in a fresh Dine, started through its dev control with no UI step: Dine's one VM per
process, as dalvikvm's one per test, graded by the same rule from the VM's output in the syslog
(artbridge's `output` category, up to its `art main returned|threw` line; returned is exit 0, threw
1, a Dine that's gone a crash). `--network`, `-f`, `--timeout` and `--update-expectations` work as
on Linux; expectations: `expectations/ios-arm64.{json,tests.txt}`.

- Dine's VM, not dalvikvm's command line: no `[run].vm_args` (it has `-Xint`, `-Xcheck:jni`,
  `-Xone-process`), no `main_args`, no `DEX_LOCATION`, ART at `[run].log_tags`. `java.class.path` is
  the test's jar and `Main` is the system loader's class, as on Linux; an `-ex.jar` lies beside that
  jar. A process can't start other processes. A test there takes nothing from the command line, ends
  its threads before `main` returns (dalvikvm waits for them, Dine doesn't) and ends its output with
  a newline.
- JNI code is linked into Dine's dev builds through the superproject's `native/dev/runtimetests`
  (that of `dine-0002-jni-args`, `dine-0018-default-verifier`, `dine-0022-app-stop`,
  `dine-0023-same-code`, `dine-0029-stays-runnable`, `dine-0032-own-kill`,
  `dine-0036-app-stop-juc`, `dine-0037-app-pools`, `dine-0041-app-statics`, `dine-0043-app-services`,
  `dine-0044-app-info`, `dine-0046-app-logging`, `dine-0050-tls-per-app`,
  `dine-0051-providers-per-app`, `dine-0053-charsets-per-app`, `dine-0055-initializer-overflow`,
  `dine-0058-bundles-per-app`, `dine-0060-lost-file-lock`, `dine-0061-unstarted-thread`, `dine-0062-released-pages`, `dine-0064-owned-by-class` and
  `dine-0065-ended-run-cleaned` is).
  `dine-0005-embedder-tag`, `dine-0007-native-libs` and `dine-0021-app-runs` have JNI code of their
  own and a `run` script, `dine-0009-no-dex2oat` a `run` script: Linux-only (the superproject's
  :=general-todo::TOOL-14=:).
- `dine-0026-reference-limit` and `dine-0027-jni-errors` turn CheckJNI off and on through a class of
  ART's own, and `dine-0028-no-one-process` starts more `dalvikvm`s: Linux-only.
- `dine-0024-shared-initializers` scans the boot jars with `dexdump` and `dine-0025-no-shared-initializers`
  needs a VM without `-Xone-process`: Linux-only.
- `dine-0038-app-channels` uses a watch service and asynchronous channels, whose natives Darwin builds
  leave out (the superproject's :=bug-tracker::ART-11=:), and `dine-0039-pools-one-app`,
  `dine-0042-app-statics-one-app`, `dine-0052-tls-one-app`, `dine-0054-charsets-one-app` and `dine-0057-initializer-overflow-one-app` need a VM without `-Xone-process`: Linux-only.
- `dine-0059-thread-birth` preloads a library and `dine-0063-dex-file-closed` reads `/proc/self/maps`: Linux-only.
- `dine-0033-app-exit`, `dine-0034-app-exit-one-app`, `dine-0035-app-cleanup` and `dine-0047-daemons-at-exit` start more
  `dalvikvm`s: Linux-only.
- `dine-0048-app-library` and `dine-0049-library-one-app` load a library that their `build` makes: Linux-only.
- `dine-0056-initializer-stack` forks: Linux-only.
- `dine-0016-host-roots` writes bundles of its own and reads the host's: Linux-only.
- `dine-0020-host-zone` starts more `dalvikvm`s, each with a `TZ` of its own: Linux-only.
- `dine-0012-lambda` loads its `-ex.jar` through `DEX_LOCATION`: Linux-only.
- Dine's art screen runs the same jars by hand, in a VM of its own (`tools/dine ios launch --no-vm`), reruns of one jar in
  its VM included; another jar needs a relaunch.

## Expectations

`expectations/linux-x86_64.json` lists every test that doesn't pass yet, with what it does
(`fail`, `crash`, `timeout`, `build-fail`, `flaky`) and why; `linux-x86_64.tests.txt` lists the
tests a whole run executes. The rules for both, and for `--update-expectations`, are in the
superproject's `tests/harness/README.md` "Baselines".

Notable entries: the older libcore (8.1/9) lacks APIs ART 10's tests use (VarHandles, `DelegateLastClassLoader`, in-memory `DexFile`, …). A few
tests need dex2oat prebuild or AOSP host tools.
