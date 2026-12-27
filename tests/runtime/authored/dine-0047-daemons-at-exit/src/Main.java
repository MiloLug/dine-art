// SPDX-License-Identifier: MIT
import java.util.concurrent.locks.LockSupport;

public class Main extends Embedder {
    static native void keepsProcess();
    static native void returnsAtEnd();
    static native void neverReturns();

    private static void daemon(Body body) {
        Thread thread = new Thread(() -> {
            try {
                body.run();
            } catch (Exception e) {
                e.printStackTrace(System.out);
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    // One ends every 20 ms, from before the VM's end until the process ends.
    static void waits() {
        for (int i = 0; i < 100; i++) {
            int ms = 100 + 20 * i, how = i % 3;
            daemon(() -> {
                Object lock = new Object();
                for (;;) {
                    if (how == 0) {
                        Thread.sleep(ms);
                    } else if (how == 1) {
                        LockSupport.parkNanos(ms * 1_000_000L);
                    } else {
                        synchronized (lock) {
                            lock.wait(ms);
                        }
                    }
                }
            });
        }
    }

    static void natives() {
        for (int i = 0; i < 4; i++)
            daemon(Main::returnsAtEnd);
    }

    // Left over after seven seconds; the stop then looks at the run once a second. Of two VMs that end half a second
    // apart, one has such a look after its end.
    static void stop(int ms) throws Exception {
        Run run = run("Stopped");
        run.thread(() -> {
            run.probe.ready.incrementAndGet();
            neverReturns();
        }).ready(1).stop();
        Thread.sleep(8_000 + ms);
        System.out.println("its threads: " + run.threads());
    }

    public static void main(String[] args) throws Exception {
        begin("daemons", app -> {});
        if (args.length == 2) {
            keepsProcess();
            switch (args[1]) {
                case "waits": waits(); break;
                case "natives": natives(); break;
                case "a run is stopped": stop(0); break;
                case "a run is stopped, half a second later": stop(500); break;
            }
            System.out.println("main returns");
            return;
        }
        Hooks.Child[] children = {
            new Hooks.Child("waits"),
            new Hooks.Child("natives"),
            new Hooks.Child("a run is stopped", "-Xone-process"),
            new Hooks.Child("a run is stopped, half a second later", "-Xone-process"),
        };
        for (Hooks.Child child : children)
            child.report();
    }
}
