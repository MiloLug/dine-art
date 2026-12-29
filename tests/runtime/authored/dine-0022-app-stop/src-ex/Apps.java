// SPDX-License-Identifier: MIT
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Iterator;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.IntStream;

/** One class per case. A frame that should have ended says so when it goes on. */
public class Apps {
    static int i;
    static volatile boolean yes = true;

    static void ready(Probe probe) {
        probe.ready.incrementAndGet();
    }

    // loops, each with one kind of poll

    static class LoopGoto implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            while (true)
                i++;
        }
    }

    static class LoopIf implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            do {
                i++;
            } while (yes);
            probe.say("went on");
        }
    }

    static class LoopSwitch implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            int at = 0;
            do {
                switch (at) {
                    case 0: at = 1; break;
                    case 1: at = 2; break;
                    case 2: at = 3; break;
                    default: at = 0; break;
                }
            } while (yes);
            probe.say("went on");
        }
    }

    static class LoopCatch implements Probe.App {
        @Override public void run(Probe probe) {
            while (true) {
                try {
                    while (true)
                        ready(probe);
                } catch (Throwable t) {
                    probe.say("caught " + t);
                } finally {
                    probe.say("finally");
                }
            }
        }
    }

    // bodies without a poll of their own, called by shared code

    static class Straight implements Runnable {
        @Override public void run() {
            i++;
        }
    }

    static class EntryRunnable implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            Shared.callForever(new Straight());
        }
    }

    static class EntryStream implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            IntStream.iterate(0, x -> x + 1).allMatch(x -> true);
        }
    }

    static class EntryIterator implements Probe.App {
        static class Endless extends java.util.AbstractList<Object> {
            @Override public int size() {
                return 1;
            }

            @Override public Object get(int at) {
                return null;
            }

            @Override public Iterator<Object> iterator() {
                return new Iterator<Object>() {
                    @Override public boolean hasNext() {
                        return true;
                    }

                    @Override public Object next() {
                        return null;
                    }
                };
            }
        }

        @Override public void run(Probe probe) {
            ready(probe);
            new java.util.HashSet<>(new Endless());
        }
    }

    static class EntryReflection implements Probe.App {
        public static void straight() {
            i++;
        }

        @Override public void run(Probe probe) throws Exception {
            java.lang.reflect.Method method = EntryReflection.class.getMethod("straight");
            method.setAccessible(true);
            ready(probe);
            Shared.invokeForever(method);
        }
    }

    static class EntryProxy implements Probe.App {
        @Override public void run(Probe probe) {
            Runnable proxy = (Runnable) Proxy.newProxyInstance(Apps.class.getClassLoader(), new Class<?>[] {Runnable.class},
                    (self, method, args) -> null);
            ready(probe);
            Shared.callForever(proxy);
        }
    }

    /** The stop meets a stack that is about to overflow. */
    static class DeepStack implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            while (true) {
                try {
                    down();
                } catch (StackOverflowError e) {
                    i++;
                }
            }
        }

        static void down() {
            i++;
            down();
        }
    }

    /** The stop finds it in the innermost of its frames, at the stack's limit, each with a monitor. */
    static class DeepLocks implements Probe.App {
        static final Object[] locks = {new Object(), new Object()};

        @Override public void run(Probe probe) {
            i = 0; // initializes Apps: at the stack's limit its initializer would overflow and break the class
            down(probe, 0);
        }

        static void down(Probe probe, int at) {
            synchronized (locks[at & 1]) {
                try {
                    down(probe, at + 1);
                } catch (StackOverflowError e) {
                    probe.count = 1; // no call: it would overflow
                    while (yes)
                        i++;
                }
            }
        }
    }

    // the instruction after a shared call that returns once the thread is to end

    static class Polymorphic implements Probe.App {
        @Override public void run(Probe probe) {
            try {
                MethodHandle mark = MethodHandles.lookup().findStatic(Shared.class, "mark",
                        MethodType.methodType(void.class, Probe.class));
                probe.untilGo();
                mark.invokeExact(probe);
            } catch (Throwable e) {
                probe.say("caught " + e);
            }
        }
    }

    static class Custom implements Probe.App {
        @Override public void run(Probe probe) {
            probe.untilGo();
            probe.thing = (Runnable) () -> i++;
        }
    }

    // waits

    static class Wait implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Object own = new Object();
            synchronized (own) {
                ready(probe);
                while (true) {
                    try {
                        own.wait();
                    } catch (InterruptedException e) {
                        probe.say("interrupted");
                    }
                }
            }
        }
    }

    static class Sleep implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            ready(probe);
            try {
                Thread.sleep(1_000_000);
            } finally {
                probe.say("finally");
            }
        }
    }

    static class Park implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            while (yes)
                LockSupport.park();
        }
    }

    static class PoolWorkers implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            ExecutorService pool = Executors.newFixedThreadPool(3);
            for (int n = 0; n < 3; n++)
                pool.submit(() -> ready(probe)).get();
        }
    }

    static class WaitForBarrier implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            ready(probe);
            Shared.BARRIER.await();
        }
    }

    static class LateBarrier implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Shared.thenAwait(() -> {
                synchronized (Shared.BARRIER_BLOCK) {
                    probe.untilGo();
                }
            });
        }
    }

    static class SleepWithOverride implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Thread thread = new Thread(() -> {
                ready(probe);
                try {
                    Thread.sleep(1_000_000);
                } catch (InterruptedException e) {
                    probe.say("interrupted");
                }
            }) {
                @Override public void interrupt() {
                    probe.say("an app's interrupt() ran");
                }
            };
            thread.setDaemon(true);
            thread.start();
        }
    }

    static class ReadChannel implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Pipe pipe = Pipe.open();
            probe.thing = pipe.source();
            ready(probe);
            while (true) {
                try {
                    pipe.source().read(ByteBuffer.allocate(1));
                } catch (java.io.IOException e) {
                    probe.say("caught " + e);
                }
            }
        }
    }

    static class Select implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Selector selector = Selector.open();
            Pipe pipe = Pipe.open();
            pipe.source().configureBlocking(false);
            pipe.source().register(selector, SelectionKey.OP_READ);
            ready(probe);
            while (yes)
                selector.select();
        }
    }

    // monitors

    static class EnterApp implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            synchronized (Shared.ENTER) {
                probe.say("entered");
            }
        }
    }

    static class DeadlockInApp implements Probe.App {
        static final Object a = new Object(), b = new Object();

        @Override public void run(Probe probe) {
            boolean first = probe.lock == null;
            probe.lock = a;
            synchronized (first ? a : b) {
                probe.meet(2);
                synchronized (first ? b : a) {
                    // a stopped thread that gets the lock, which the other's end left, goes on to its next poll
                    for (int i = 0; i < 2; i++)
                        Thread.yield();
                    probe.say("has both");
                }
            }
        }
    }

    static class DeadlockInShared implements Probe.App {
        static final Object a = new Object(), b = new Object();
        static int next;

        @Override public void run(Probe probe) {
            boolean first;
            synchronized (DeadlockInShared.class) {
                first = next++ == 0;
            }
            Shared.both(first ? a : b, first ? b : a, probe, 2);
        }
    }

    static class DeadlockOfVectors implements Probe.App {
        static final java.util.Vector<Object> a = new java.util.Vector<>(), b = new java.util.Vector<>();
        static int next;

        @Override public void run(Probe probe) {
            boolean first;
            synchronized (DeadlockOfVectors.class) {
                first = next++ == 0;
            }
            while (true) {
                (first ? a : b).addAll(first ? b : a);
                ready(probe);
            }
        }
    }

    static class TradeLocks implements Probe.App {
        static final Object a = new Object(), b = new Object();
        static int next;

        @Override public void run(Probe probe) {
            boolean first;
            synchronized (TradeLocks.class) {
                first = next++ == 0;
            }
            Shared.trade(first ? a : b, first ? b : a, probe);
        }
    }

    static class DeadlockOfThree implements Probe.App {
        static final Object[] locks = {new Object(), new Object(), new Object()};
        static int next;

        @Override public void run(Probe probe) {
            int at;
            synchronized (DeadlockOfThree.class) {
                at = next++;
            }
            Shared.both(locks[at], locks[(at + 1) % 3], probe, 3);
        }
    }

    /** The other lock, and the one its cleanup needs, are another app's. */
    static class DeadlockWithOther implements Probe.App {
        @Override public void run(Probe probe) {
            Object[] locks = (Object[]) probe.thing;
            Shared.bothThenCleanup(locks[0], locks[1], locks[2], probe);
        }
    }

    static class DeadlockWithInitializer implements Probe.App {
        static final Object a = new Object(), b = new Object();
        static int next;

        @Override public void run(Probe probe) {
            boolean first;
            synchronized (DeadlockWithInitializer.class) {
                first = next++ == 0;
            }
            if (first) {
                Inits.inDeadlock = probe;
                probe.lock = b;
                synchronized (a) {
                    Inits.InDeadlock.touch();
                }
            } else {
                while (probe.lock == null)
                    Thread.yield();
                Shared.both(b, a, probe, 2);
            }
        }
    }

    /** Waits in a shared frame for a lock whose owner runs: no deadlock. */
    static class EnterInShared implements Probe.App {
        @Override public void run(Probe probe) {
            Shared.enter(probe.lock, probe);
        }
    }

    static class WaitReacquire implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Object own = new Object();
            probe.lock = own;
            synchronized (own) {
                ready(probe);
                own.wait();
            }
        }
    }

    static class Recursive implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.RECURSIVE) {
                synchronized (Shared.RECURSIVE) {
                    again(probe);
                }
                probe.say("held after the inner blocks");
            }
            probe.say("went on");
        }

        static void again(Probe probe) {
            synchronized (Shared.RECURSIVE) {
                probe.untilGo();
            }
            probe.say("held in the caller");
        }
    }

    static class Contender implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            synchronized (Shared.CONTENDED) {
                probe.count = 1;
            }
        }
    }

    /** Changes between a lock of its own and a shared one. */
    static class SwapLocks implements Probe.App {
        @Override public void run(Probe probe) {
            Object own = new Object();
            while (true) {
                synchronized (own) {
                    ready(probe);
                }
                synchronized (Shared.SWAP) {
                    probe.count++;
                    ready(probe);
                    probe.count++;
                }
            }
        }
    }

    /** The stop finds it with a lock of its own only; it enters the shared one right after. */
    static class EntersShared implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (new Object()) {
                ready(probe);
                spin(10);
                synchronized (Shared.SWAP) {
                    probe.count++;
                    spin(300);
                    probe.count++;
                }
            }
        }

        static void spin(int ms) {
            long end = System.nanoTime() + ms * 1_000_000L;
            while (System.nanoTime() < end)
                i++;
        }
    }

    static native void attachAndCall(ThreadGroup group, Probe probe); // calls back below, again and again
    @dalvik.annotation.optimization.FastNative
    static native void stayRunnable(); // until Main lets it go

    static class AttachedCalls implements Probe.App {
        public static void called() {
            i++;
        }

        @Override public void run(Probe probe) {
            attachAndCall(Thread.currentThread().getThreadGroup(), probe);
        }
    }

    static class StaysRunnable implements Probe.App {
        @Override public void run(Probe probe) {
            stayRunnable();
        }
    }

    static native void enterNative(Object lock);
    static native void holdNative(Object lock, Probe probe, boolean exits); // calls the next one

    static void turnUntilGo(Probe probe) {
        ready(probe);
        while (!probe.go)
            probe.count++;
        probe.say("the callback ends");
    }

    static class HeldByJni implements Probe.App {
        @Override public void run(Probe probe) {
            holdNative(Shared.JNI, probe, true);
            probe.say("went on after the native");
        }
    }

    static class LeftBySynchronized implements Probe.App {
        @Override public void run(Probe probe) {
            Shared.anApps = this;
            leaveNative(Apps.class, Shared.JNI, probe);
            probe.say("went on after the native");
        }

        synchronized native void leaveNative(Class<?> apps, Object lock, Probe probe);
    }

    static class LeftByJni implements Probe.App {
        @Override public void run(Probe probe) {
            holdNative(Shared.JNI, probe, false);
            probe.say("went on after the native");
        }
    }

    static synchronized native void syncNative();

    static class SyncNative implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe); // initializes Apps, which needs its monitor too
            probe.lock = Apps.class;
            while (!probe.go)
                Thread.yield();
            ready(probe);
            syncNative();
        }
    }

    static class JniMonitor implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            enterNative(probe.lock);
        }
    }

    // blocks on shared objects: they go on until they end or until the deadline

    static class HeldEnds implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.ENDS) {
                ready(probe);
                while (!probe.go)
                    turn(probe);
                try {
                    throw new IllegalStateException("caught in the block");
                } catch (IllegalStateException e) {
                    probe.say(e.getMessage());
                } finally {
                    probe.say("finally in the block");
                }
            }
            probe.say("went on after the block");
        }

        static void turn(Probe probe) {
            probe.count++;
        }
    }

    static class HeldWaits implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.WAITS) {
                ready(probe);
                for (int n = 0; n < 5; n++) {
                    try {
                        Shared.WAITS.wait(100);
                    } catch (InterruptedException e) {
                        probe.say("interrupted");
                    }
                }
                probe.say("waited");
            }
            probe.say("went on after the block");
        }
    }

    static class HeldSleeps implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.SLEEPS) {
                ready(probe);
                try {
                    Thread.sleep(500);
                    probe.say("slept");
                } catch (InterruptedException e) {
                    probe.say("interrupted");
                }
            }
            probe.say("went on after the block");
        }
    }

    static class HeldSecondMonitor implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.SECOND) {
                ready(probe);
                synchronized (probe.lock) {
                    probe.say("has the second");
                }
                probe.say("released the second");
            }
            probe.say("went on after the block");
        }
    }

    static class HeldEndless implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.ENDLESS) {
                while (true)
                    ready(probe);
            }
        }
    }

    /** Each inner exit asks again whether the thread is held back. */
    static class HeldBehindMany implements Probe.App {
        @Override public void run(Probe probe) {
            Object last = Shared.many[Shared.many.length - 1];
            synchronized (last) {
                ready(probe);
                while (!probe.go) {
                    synchronized (last) {
                        probe.count++;
                    }
                }
                probe.say("finished the block");
            }
            probe.say("went on after the block");
        }
    }

    /** The first search comes at the exit of the inner block: a Class needs none. */
    static class HeldBehindManyLater implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.many[Shared.many.length - 1]) {
                synchronized (Shared.class) {
                    ready(probe);
                    while (!probe.go)
                        i++;
                }
                for (int n = 0; n < 1000; n++)
                    i++;
                probe.say("finished the block");
            }
            probe.say("went on after the block");
        }
    }

    static class HeldInMap implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.MAP.get("lock")) {
                while (true)
                    ready(probe);
            }
        }
    }

    static class HeldClass implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Inits.class) {
                while (true)
                    ready(probe);
            }
        }
    }

    /** Shared code has the object whose synchronized native method runs. */
    static class HeldByNative implements Probe.App {
        @Override public void run(Probe probe) {
            Shared.anApps = this;
            untilGo(probe);
            probe.say("went on");
        }

        synchronized native void untilGo(Probe probe);
        synchronized native void throwOne();
    }

    /** Each end of the native releases an object that others can reach, but the outer block keeps the thread. */
    static class NativeThrows implements Probe.App {
        @Override public void run(Probe probe) {
            HeldByNative own = new HeldByNative();
            Shared.thrower = own;
            synchronized (own) {
                ready(probe);
                while (!probe.go) {
                    try {
                        own.throwOne();
                    } catch (IllegalStateException e) {
                        if (!"thrown by the native".equals(e.getMessage()))
                            probe.say("another message");
                        probe.count++;
                    }
                }
                probe.say("caught in the block");
            }
        }
    }

    static class HeldGroup implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Thread.currentThread().getThreadGroup().getParent()) {
                while (true)
                    ready(probe);
            }
        }
    }

    static class HeldLiteral implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized ("a string constant is one object for all apps") {
                while (true)
                    ready(probe);
            }
        }
    }

    /** d8 leaves the handler out: nothing in the block can throw. */
    static class HeldNoHandler implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            synchronized (Shared.NO_HANDLER) {
                int n = 0;
                while (true)
                    n++;
            }
        }
    }

    static class HeldChannel implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            Pipe pipe = Pipe.open();
            synchronized (Shared.CHANNEL) {
                ready(probe);
                pipe.source().read(ByteBuffer.allocate(1));
            }
        }
    }

    static class PrivateMonitor implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (new Object()) {
                while (true)
                    ready(probe);
            }
        }
    }

    static class OwnEndHeld implements Probe.App {
        @Override public void run(Probe probe) {
            synchronized (Shared.OWN_END) {
                ready(probe);
                Probe.endRun();
                probe.say("went on");
                turn();
                probe.say("went on");
            }
        }

        static void turn() {}
    }

    /** A read without a Thread.blocker, inside a block on a shared object. */
    static class LeftOverRead implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            InputStream in = (InputStream) probe.thing;
            synchronized (Shared.READ) {
                ready(probe);
                in.read();
            }
        }
    }

    // initializers

    static class AppInit implements Probe.App {
        static Probe probe;

        static class Endless {
            static {
                while (yes)
                    ready(probe);
            }

            static void touch() {}
        }

        @Override public void run(Probe probe) {
            AppInit.probe = probe;
            Endless.touch();
        }
    }

    static class InitSleeps implements Probe.App {
        @Override public void run(Probe probe) {
            Inits.probe = probe;
            Inits.Sleeps.touch();
            probe.say("went on");
        }
    }

    static class InitCallsApp implements Probe.App {
        @Override public void run(Probe probe) {
            Inits.hook = () -> {
                try {
                    while (!probe.go)
                        ready(probe);
                    throw new IllegalStateException();
                } catch (IllegalStateException e) {
                    probe.say("handled in the initializer");
                }
            };
            Inits.CallsApp.touch();
            probe.say("went on");
        }
    }

    static class InitAfterStop implements Probe.App {
        @Override public void run(Probe probe) {
            Shared.initLater(probe);
            probe.say("went on");
        }
    }

    static class InitInterrupted implements Probe.App {
        @Override public void run(Probe probe) {
            probe.thing = Thread.currentThread();
            Inits.interrupted = probe;
            Inits.Interrupted.touch();
            probe.say("went on");
        }
    }

    static class InitEndless implements Probe.App {
        @Override public void run(Probe probe) {
            Inits.endless = probe;
            Inits.Endless.touch();
        }
    }

    static class InitOwnEnd implements Probe.App {
        @Override public void run(Probe probe) {
            Inits.ownEndHook = () -> {
                ready(probe);
                Probe.endRun();
                probe.say("went on");
            };
            Inits.OwnEnd.touch();
        }
    }

    static class WaitForInit implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            Inits.Slow.touch();
            probe.say("went on");
        }
    }

    /** Comes to the wait only after the stop: a field, as a call would end the frame before. */
    static class WaitForInitLater implements Probe.App {
        @Override public void run(Probe probe) {
            probe.untilGo();
            i = Inits.Slow.value;
            probe.untilGo();
            probe.say("went on");
        }
    }

    static class SharedClassLocked implements Probe.App {
        @Override public void run(Probe probe) {
            ready(probe);
            Inits.Locked.touch();
            probe.say("went on");
        }
    }

    // many threads, garbage

    static class ManyThreads implements Probe.App {
        @Override public void run(Probe probe) {
            for (int n = 0; n < 50; n++) {
                Thread thread = new Thread(() -> {
                    while (yes)
                        if (probe.go)
                            ready(probe);
                });
                thread.setDaemon(true);
                thread.start();
            }
            probe.go = true;
        }
    }

    static class Garbage implements Probe.App {
        @Override public void run(Probe probe) {
            Iterator<?>[] kept = new Iterator<?>[1000];
            for (int n = 0; ; n++) {
                kept[n % 1000] = java.util.Arrays.asList(new Object[100]).iterator();
                if (n % 10_000 == 0) {
                    ready(probe);
                    Runtime.getRuntime().gc();
                }
            }
        }
    }
}
