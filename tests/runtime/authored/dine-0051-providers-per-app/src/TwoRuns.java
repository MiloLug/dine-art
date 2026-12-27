// SPDX-License-Identifier: MIT
/** Rows about what one app, another and a thread of no app each get. */
public class TwoRuns extends Embedder {
    static Run a, b;

    interface Get<T> {
        T get() throws Exception;
    }

    static void twoNew() {
        a = new Run("a");
        b = new Run("b");
    }

    /** What get gives on a new thread of run, or of no app. */
    static <T> T on(Run run, Get<T> get) throws Exception {
        Object[] got = {null};
        Thread thread = new Thread(run == null ? OUTSIDE : run.group, () -> {
            try {
                got[0] = get.get();
            } catch (Throwable e) {
                System.out.println("THREW " + e);
                e.printStackTrace(System.out);
            }
        });
        thread.setDaemon(true);
        thread.start();
        thread.join(60_000);
        if (thread.isAlive())
            System.out.println("DOESN'T END: " + thread.getStackTrace()[0]);
        @SuppressWarnings("unchecked") T value = (T) got[0];
        return value;
    }

    static void call(Run run, Body body) throws Exception {
        on(run, () -> {
            body.run();
            return null;
        });
    }

    static String found(Get<?> get) throws Exception {
        return "a " + on(a, get) + ", b " + on(b, get) + ", VM " + on(null, get);
    }

    /** a changes it, then the VM; each time what a, b, the VM and a run that starts now find. */
    static void row(String what, Get<?> get, Body ofA, Body ofVm) throws Exception {
        twoNew();
        String before = found(get);
        call(a, ofA);
        String after = found(get);
        call(null, ofVm);
        System.out.println(what + ":\n  at first " + before + "\n  a's own  " + after + "\n  the VM's " + found(get)
                + ", a new run " + on(new Run("c"), get));
    }
}
