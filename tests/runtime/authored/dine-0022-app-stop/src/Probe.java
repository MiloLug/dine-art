// SPDX-License-Identifier: MIT
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** What one case's threads and Main tell each other. */
public class Probe {
    /** What an app does on a thread of its run. */
    public interface App {
        void run(Probe probe) throws Exception;
    }

    public volatile boolean go;
    public volatile int count;
    public volatile Object lock, thing;
    public final AtomicInteger ready = new AtomicInteger();
    private final List<String> said = new ArrayList<>();

    public synchronized void say(String what) {
        said.add(what);
    }

    public synchronized String said() {
        return String.join(", ", said);
    }

    /** Until then in a shared frame, without a wait. */
    public void untilGo() {
        ready.incrementAndGet();
        while (!go)
            Thread.yield();
    }

    /** Until n threads have come here. */
    public void meet(int n) {
        ready.incrementAndGet();
        while (ready.get() < n)
            Thread.yield();
    }

    public static void endRun() {
        Embedder.stopCurrent();
    }
}
