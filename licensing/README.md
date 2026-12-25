<!-- SPDX-License-Identifier: MIT -->
# Licensing of dine-art

Most of this repo is code by others: Android's, OpenJDK's and libraries. There is no license for the repo as a whole, so it has no license file in its
top folder. Nobody with legal training has reviewed this.

## What is MIT

[`LICENSE-MIT.txt`](LICENSE-MIT.txt) covers:

- A file marked `SPDX-License-Identifier: MIT` in its first lines: written by Lia Va, or for this fork in clean rooms.
- Lia Va's edits inside files under another license, OpenJDK's too. The file as a whole keeps that license.

## What isn't

| What | Where | License |
|---|---|---|
| AOSP code | most of the repo | Apache 2.0, or as the header or the folder's `NOTICE` or `MODULE_LICENSE_*` says |
| libraries | `external/` | as their files state |
| time zone data | `external/icu/` | Unicode License V3 (`external/icu/LICENSE.icu-data`) |
| OpenJDK code | `libcore/ojluni/src`, `art/openjdkjvm`, `art/openjdkjvmti` | the GNU GPL version 2 with the Classpath exception |
| 233 of OpenJDK's tests | `libcore/ojluni/src/test` | the GNU GPL version 2 without the exception, as each header states. No build of ours contains them |
| art_standalone's edits in AOSP's and OpenJDK's files, and makefiles it added | all over the repo | none stated |

A build that links GPL code without the Classpath exception is under the GPL as a whole.

**Open risks:** art_standalone's authors never said under which license their edits are. 2,475 files came in without any notice; nearly all belong to
known libraries or to Android.

## What has to be MIT

- **Every new file that we write.** Its first lines say `SPDX-License-Identifier: MIT`.
- **Our lines in any other file.** They need no mark.
- **Not ported code.** Code taken from AOSP, OpenJDK or a library stays in a file under its own license and notice. OpenJDK's never goes into an MIT file.
- **Never in this repo:** new code from upstream art_standalone that isn't AOSP's or a library's, and GPL code without the Classpath exception.

## History

Earlier commits hold art_standalone's own files, which state no license, and the Java part of wolfSSL under the GPL (removed in `1d92f2b7`).
What replaced them, with specs and session logs, is in the dine repo:
<https://github.com/MiloLug/dine/tree/main/licensing/reimplementation-logs/gpl-purge-1>
