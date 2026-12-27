// SPDX-License-Identifier: MIT
import java.lang.ref.AppStatic;

/** Main gets its fields before its initializer has run. */
class Early {
    @AppStatic static boolean z;
    @AppStatic static Object o = "the VM's";
}
