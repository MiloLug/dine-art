// SPDX-License-Identifier: MIT
package java.lang.ref;

/**
 * One thread's work that must not stand still, for a {@link Watchdog}: the thread says when it begins
 * and ends a piece of it.
 *
 * @hide
 */
public abstract class WatchedWork {
    private volatile Object item;
    private volatile int count; // written by the working thread alone

    // the watchdog's
    private int countSeen;
    private int ticks;
    private int refusals;

    /** The calling thread works on item from now on. */
    public final void begin(Object item) {
        count++; // before item: who sees the new item sees the new count too
        this.item = item;
    }

    /** The piece goes on: it has got a step further. */
    public final void moved() {
        count++;
    }

    public final void end() {
        item = null;
    }

    /**
     * The thread works on item since LIMIT_TICKS. Called on the watchdog's thread; returns what tells
     * it, once. Null, or an OutOfMemoryError: called again at the next tick.
     */
    protected abstract Runnable hangs(Object item);

    /** How often {@link #hangs} has given null for this piece. */
    final int refusals() {
        return refusals;
    }

    final Runnable tick(boolean fromZero) {
        Object current = item;
        int now = count;
        if (fromZero || current == null || now != countSeen) {
            countSeen = now;
            ticks = 0;
            refusals = 0;
        } else if (ticks < Watchdog.LIMIT_TICKS - 1) {
            ticks++;
        } else if (ticks < Watchdog.LIMIT_TICKS) {
            Runnable tells = hangs(current);
            if (tells != null)
                ticks = Watchdog.LIMIT_TICKS;
            else
                refusals++;
            return tells;
        }
        return null;
    }
}
