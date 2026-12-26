// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/** Uses a pool, a lock of its own and a shared one, and says so with each round. */
public class App implements BiConsumer<Object, InputStream> {
    private static int started;
    private static final Object lock = new Object();
    private static int guarded;

    @Override public void accept(Object told, InputStream in) {
        Main.Probe probe = (Main.Probe) told;
        probe.runsOfThisCode = ++started;
        if (in != null)
            new Thread(() -> read(in, probe)).start();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            while (true) {
                Future<Integer> next = pool.submit(() -> {
                    synchronized (lock) {
                        return ++guarded;
                    }
                });
                synchronized (Main.class) {
                    probe.beats++;
                }
                if (next.get() != probe.beats)
                    probe.finished += "a lost round ";
            }
        } catch (Exception e) {
            probe.finished += e + " ";
        } finally {
            probe.finished += "finally ";
        }
    }

    private static void read(InputStream in, Main.Probe probe) {
        probe.hangs = true;
        try {
            in.read();
        } catch (IOException e) {
            // the pipe is closed at the end
        }
        probe.returned = true;
    }
}
