// SPDX-License-Identifier: MIT
package java.lang.ref;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a static field of a shared class, one of the boot or the system loader, that has a value per
 * run of an app with -Xone-process; without the option it is an ordinary field. For a single value; a
 * table that shared code fills is a {@link PerApp}.
 *
 * <p>A thread of a run writes the run's value, null too, and reads the VM's until the run has set its
 * own. Threads of no app have values of their own in the same way, all of them the same ones, from the
 * first run on; until then they write the VM's. The initializer of a shared class has the VM's, whichever
 * thread runs it, but not an app's code that it calls.
 *
 * <p>What is derived from such a value and kept in a static has to be marked as well, and compared
 * with its source at each read, or dropped by whatever sets the source: the two can be set apart from
 * each other.
 *
 * <p>ART aborts for a public field that isn't final, and for more than CleanupDomain.STATICS_SIZE
 * fields.
 *
 * @hide
 */
@Retention(RetentionPolicy.RUNTIME) // d8 drops the others
@Target(ElementType.FIELD)
public @interface AppStatic {}
