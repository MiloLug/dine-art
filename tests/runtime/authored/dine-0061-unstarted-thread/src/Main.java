// SPDX-License-Identifier: MIT
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public class Main extends Embedder {
    static native long signalStack();

    static final long TOO_LARGE = 1L << 50; // more than an address space has

    static int depth(int n) {
        return depth(n + 1) + 1;
    }

    /** What the thread that makes a failing start has after it. */
    static void parent(String what, Body start) throws Exception {
        String[] got = {"NOTHING"};
        Thread parent = new Thread(OUTSIDE, () -> {
            long before = signalStack();
            String thrown = "STARTED";
            try {
                start.run();
            } catch (Throwable e) {
                thrown = (e instanceof InvocationTargetException ? e.getCause() : e).getClass().getSimpleName();
            }
            long after = signalStack();
            String overflow = "NO OVERFLOW";
            try {
                depth(0);
            } catch (StackOverflowError e) {
                overflow = "survives an overflow";
            }
            got[0] = thrown + ", " + (before == 0 ? "NO signal stack before" : after == before ? "keeps its signal stack"
                    : after == 0 ? "LOST its signal stack" : "has ANOTHER signal stack") + ", " + overflow;
        });
        parent.start();
        parent.join();
        System.out.println(what + ": " + got[0] + ", ends");
    }

    public static void main(String[] args) throws Exception {
        begin("unstarted", app -> {});
        // The native part of Thread.start: the Java part refuses, too, once it sees that the run has ended.
        Method create = Thread.class.getDeclaredMethod("nativeCreate", Thread.class, long.class, boolean.class);
        create.setAccessible(true);
        Run ended = new Run("ended");
        ended.stop();
        for (int n = 0; n < 3; n++) {
            Thread late = new Thread(ended.group, () -> System.out.println("RUNS"));
            parent("a run that has ended", () -> create.invoke(null, late, 0L, true));
            Thread large = new Thread(OUTSIDE, () -> System.out.println("RUNS"), "large", TOO_LARGE);
            parent("no stack that large", large::start);
        }
        ended.finish();
        end();
    }
}
