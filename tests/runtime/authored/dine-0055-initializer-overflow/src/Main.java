// SPDX-License-Identifier: MIT
import java.lang.ref.CleanupDomain;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** What an overflow in the first use of a class leaves to the next app. */
public class Main extends TwoRuns {
    static native int left();
    static native boolean lookup(Class<?> of);
    static native int entered();
    static native boolean lookupWith(Class<?> of, int left);
    static native boolean lookupOnSmall(ThreadGroup group, Class<?> of, int stackSize);

    static final int ERRONEOUS = 2, INITIALIZED = 14; // ClassStatus
    static Field status;

    static int status(Class<?> of) throws Exception {
        return status.getInt(of) >>> 28;
    }

    interface Use {
        void of(Class<?> type) throws Throwable;
    }

    static final Use INITIALIZE = type -> Class.forName(type.getName(), true, type.getClassLoader());

    static int overflows;
    static Throwable other; // the first that was no overflow

    /** Uses it in each frame on the way back from a full stack, until a use ends well or not by an overflow. */
    static boolean deep(Use use, Class<?> type) {
        boolean done = false;
        try {
            done = deep(use, type);
        } catch (StackOverflowError e) {
            // here is the end of the stack
        }
        if (done)
            return true;
        try {
            use.of(type);
            return true;
        } catch (StackOverflowError e) {
            overflows++;
            return false;
        } catch (Throwable e) {
            other = e;
            return true;
        }
    }

    static int least; // left() at the end of the stack

    private static void sink() {
        least = Math.min(least, left());
        sink();
    }

    /** With the option a thread has more stack, but no more for ordinary code. */
    static void stack() throws Exception {
        int used = on(a, () -> {
            int first = left();
            least = first;
            try {
                sink();
            } catch (StackOverflowError e) {
                // least is what remained
            }
            return first - least;
        });
        System.out.println("what a new thread can use: " + (Math.abs(used - (1 << 20)) < 1 << 14 ? "1 MB" : used + " BYTES"));
    }

    static int depth;

    static int depth() {
        depth = 0;
        try {
            down();
        } catch (StackOverflowError e) {
            // depth is what fitted
        }
        return depth;
    }

    private static void down() {
        depth++;
        down();
    }

    /** What the class is for run: its state after an ordinary use. */
    static String use(Run run, Class<?> type) throws Exception {
        return on(run, () -> {
            try {
                INITIALIZE.of(type);
            } catch (Throwable e) {
                return e.getClass().getSimpleName();
            }
            return status(type) == INITIALIZED ? "fine" : "STATUS " + status(type);
        });
    }

    static void row(String what, Class<?> type) throws Exception {
        System.out.println(what + ": " + use(b, type));
    }

    /** Every class of the boot jars that the VM's start left alone. */
    static void bootClasses() throws Exception {
        List<Class<?>> types = new ArrayList<>();
        for (String name : Names.ALL) {
            Class<?> type = Class.forName(name, false, null);
            if (status(type) != INITIALIZED)
                types.add(type);
        }
        List<String> wrong = new ArrayList<>();
        Thread thread = new Thread(a.group, () -> {
            for (Class<?> type : types) {
                other = null;
                deep(INITIALIZE, type);
                if (other != null && !(other instanceof NoClassDefFoundError))
                    wrong.add("FAILS BY ITSELF: " + type.getName() + ": " + other);
            }
        });
        thread.start();
        thread.join(90_000);
        if (thread.isAlive())
            System.out.println("DOESN'T END: " + thread.getStackTrace()[0]);
        call(b, () -> {
            for (Class<?> type : types) {
                try {
                    INITIALIZE.of(type);
                } catch (Throwable e) {
                    wrong.add("BROKEN: " + type.getName() + ": " + e);
                }
            }
        });
        wrong.forEach(System.out::println);
        System.out.println("boot classes: " + (types.size() < 1000 ? "ONLY " + types.size() : "over 1000")
                + (overflows < 1000 ? ", ONLY " + overflows + " OVERFLOWS" : "") + ", wrong " + wrong.size());
    }

    static void nativeCode() throws Exception {
        Class<?> type = Shared.FromNative.class;
        boolean[] found = {false};
        call(a, () -> deep(of -> found[0] = lookup(of), type));
        System.out.println("a native's lookup at the end of the stack: "
                + (found[0] && entered() == 1 ? "found at once" : "FOUND " + found[0] + " after " + entered()));
        row("  then", type);

        Class<?> deeper = Shared.DeepNative.class;
        System.out.println("a lookup by native code that went deep: " + on(a, () -> {
            try {
                return lookupWith(deeper, 100_000);
            } catch (StackOverflowError e) {
                return "StackOverflowError";
            }
        }));
        row("  then", deeper);

        System.out.println("a lookup on a native thread with 64 KB: " + lookupOnSmall(a.group, Shared.OnSmall.class, 64 << 10));
        row("  then", Shared.OnSmall.class);
    }

    static void waysOut() throws Exception {
        int[] depths = new int[2];
        call(a, () -> {
            depths[0] = depth();
            deep(INITIALIZE, Shared.Throws.class);
            depths[1] = depth();
            deep(INITIALIZE, Shared.AfterThrow.class);
        });
        System.out.println("an initializer that throws at the end of the stack: " + use(b, Shared.Throws.class));
        System.out.println("  the thread's stack after it: " + (Math.abs(depths[0] - depths[1]) <= 2 ? "as before" : depths[0] + " THEN " + depths[1]));
        row("  its next first use", Shared.AfterThrow.class);
    }

    static final Object LOCK = new Object(); // a shared object: a stop waits until it is released

    static void stopping() throws Exception {
        Run run = new Run("c");
        run.thread(() -> {
            synchronized (LOCK) {
                run.probe.untilGo();
                deep(INITIALIZE, Shared.WhileStopping.class);
            }
        });
        run.ready(1).stop().probe.go = true;
        run.report();
        row("  the class it used at the end of its stack", Shared.WhileStopping.class);
    }

    static void together() throws Exception {
        Thread first = new Thread(a.group, () -> deep(INITIALIZE, Shared.Slow.class));
        first.start();
        await(30, () -> Shared.slow.ready.get() == 1);
        Thread second = new Thread(b.group, () -> {
            try {
                INITIALIZE.of(Shared.Slow.class);
                Shared.slow.say("fine");
            } catch (Throwable e) {
                Shared.slow.say(e.getClass().getSimpleName());
            }
        });
        second.start();
        if (!await(30, () -> second.getState() == Thread.State.WAITING))
            System.out.println("IT DOESN'T WAIT: " + second.getState());
        Shared.slow.go = true;
        first.join();
        second.join();
        System.out.println("a second app that waits for the class: " + Shared.slow.said());
    }

    static void ownClass() throws Exception {
        String[] got = new String[2];
        Class<?> ofA = a.loader.loadClass("Apps$Own"), ofB = b.loader.loadClass("Apps$Own");
        call(a, () -> deep(INITIALIZE, ofA));
        System.out.println("an app's own class: " + use(a, ofA) + ", another app's " + use(b, ofB));
    }

    public static void main(String[] args) throws Exception {
        begin("initoverflow", app -> {});
        status = Class.class.getDeclaredField("status");
        status.setAccessible(true);
        twoNew();
        call(a, () -> deep(INITIALIZE, Shared.Plain.class)); // the first overflow of the VM
        row("a shared class", Shared.Plain.class);
        call(a, () -> deep(INITIALIZE, Shared.Nested.class));
        row("with a superclass and an interface", Shared.Nested.class);
        stack();
        ownClass();
        if (CleanupDomain.ONE_PROCESS) {
            nativeCode();
            waysOut();
            stopping();
            together();
            bootClasses();
        }
        end();
    }
}
