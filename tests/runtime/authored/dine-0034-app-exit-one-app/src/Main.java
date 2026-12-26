// SPDX-License-Identifier: MIT
import java.io.File;
import sun.misc.Cleaner;

public class Main extends Embedder {
    private static final String[] CHILDREN = {"exit", "halt", "uncaught", "hooked exit", "hooked exit of no app",
            "hooked halt", "hooked failure", "hooked failure of no app", "cleaner", "finalizer, no handler",
            "finalizer, handler", "hooked finalizer"};

    public static void main(String[] args) throws Exception {
        countsUncaught = false;
        begin("appexit", app -> {});
        if (args.length == 2) {
            child(args[1]);
            Thread.sleep(40_000);
            System.out.println("STILL THERE");
            Runtime.getRuntime().halt(98);
        }
        Hooks.Child[] children = new Hooks.Child[CHILDREN.length];
        for (int i = 0; i < children.length; i++)
            children[i] = new Hooks.Child(CHILDREN[i]);
        oneHandler();
        groupsEnd();
        for (Hooks.Child child : children) {
            child.report();
            System.out.println("  its file: " + (fileOf(child.name).exists() ? "there" : "gone"));
        }
    }

    static void oneHandler() throws Exception {
        Run a = run("a");
        System.out.println("starts as the last one: "
                + (Thread.getDefaultUncaughtExceptionHandler() == AppEnd.LAST_HANDLER));
        a.thread(() -> Thread.setDefaultUncaughtExceptionHandler((thread, e) -> System.out.println("a's got " + e.getMessage())))
                .joined();
        two.thread(() -> {
            throw new AssertionError("two's");
        }).joined();
    }

    /** Who waits on a group's monitor is woken by the end of its last thread. */
    static void groupsEnd() throws Exception {
        ThreadGroup group = new ThreadGroup("group");
        Thread thread = new Thread(group, () -> {
            synchronized (group) { // the waiter is in wait() now
            }
        });
        synchronized (group) {
            thread.start();
            long start = System.nanoTime();
            while (group.activeCount() > 0 && System.nanoTime() - start < 20_000_000_000L)
                group.wait(20_000);
            System.out.println("woken: " + (System.nanoTime() - start < 10_000_000_000L));
        }
    }

    static class Hangs {
        @Override protected void finalize() throws Exception {
            Thread.sleep(60_000);
        }
    }

    // methods of their own: no register of the caller keeps the object
    static void makeHangs() {
        new Hangs();
    }

    static void makeCleaner() {
        Cleaner.create(new Object(), () -> {
            throw new IllegalStateException("of a Cleaner");
        });
    }

    static File fileOf(String child) {
        return new File("file of " + child);
    }

    static void child(String name) throws Exception {
        boolean hooked = name.startsWith("hooked");
        Hooks.set(hooked, hooked, true);
        File file = fileOf(name);
        file.createNewFile();
        file.deleteOnExit();
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("shutdown hook")));
        Run a = run("a");
        switch (name) {
            case "exit":
                System.exit(3);
            case "halt":
                Runtime.getRuntime().halt(4);
            case "uncaught":
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        main.join();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }));
                throw new IllegalStateException("on purpose");
            case "hooked exit":
                a.thread(() -> System.exit(3));
                break;
            case "hooked exit of no app":
                System.exit(3);
            case "hooked halt":
                a.thread(() -> Runtime.getRuntime().halt(4));
                break;
            case "hooked failure":
                a.thread(() -> {
                    throw new AssertionError("on purpose");
                });
                break;
            case "hooked failure of no app":
                throw new IllegalStateException("on purpose");
            case "cleaner":
                makeCleaner();
                Runtime.getRuntime().gc();
                break;
            case "finalizer, handler":
                Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
                    System.out.println("on " + thread.getName() + ": " + e.getMessage());
                    Runtime.getRuntime().halt(5);
                });
                makeHangs();
                Runtime.getRuntime().gc();
                break;
            case "finalizer, no handler":
                Thread.setDefaultUncaughtExceptionHandler(null);
                // fall through
            case "hooked finalizer":
                makeHangs();
                Runtime.getRuntime().gc();
                break;
        }
    }
}
