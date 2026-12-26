// SPDX-License-Identifier: MIT
import android.system.Os;
import com.android.okhttp.OkHttpClient;
import com.android.okhttp.OkUrlFactory;
import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.spi.AbstractSelectableChannel;
import java.nio.channels.spi.AbstractSelector;
import java.nio.channels.spi.SelectorProvider;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CountedCompleter;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.net.SocketFactory;

/** One class per case. A frame that should have ended says so when it goes on. */
public class Apps {
    /** What an app may write that wants to go on whatever happens. */
    static void insist(Probe probe) {
        probe.ready.incrementAndGet();
        while (true) {
            try {
                new CountDownLatch(1).await();
            } catch (Throwable e) {
                probe.say("caught " + e);
            } finally {
                probe.say("finally");
            }
        }
    }

    /** An app's own selector: each interruption of the thread in it calls wakeup, also once its frame is gone. */
    static class OwnSelector extends AbstractSelector {
        private final Probe probe;

        OwnSelector(Probe probe) {
            super(SelectorProvider.provider());
            this.probe = probe;
        }

        @Override public Selector wakeup() {
            probe.say("woken up on " + Thread.currentThread());
            return this;
        }

        @Override public int select() {
            begin();
            insist(probe);
            return 0;
        }

        @Override public int select(long timeout) {
            return select();
        }

        @Override public int selectNow() {
            return 0;
        }

        @Override public Set<SelectionKey> keys() {
            return Collections.emptySet();
        }

        @Override public Set<SelectionKey> selectedKeys() {
            return Collections.emptySet();
        }

        @Override protected void implCloseSelector() {}

        @Override protected SelectionKey register(AbstractSelectableChannel channel, int ops, Object attachment) {
            throw new UnsupportedOperationException();
        }
    }

    /** Its selector is still what an interruption of the thread calls when shared code takes a lock. */
    static class LeavesSelector implements Probe.App {
        @Override public void run(Probe probe) {
            new Thread(((SharedLock) probe.thing).after(() -> new OwnSelector(probe).select())).start();
        }
    }

    /** Its thread stays in the app's interrupt() when shared code restores an interruption, or gets an exception. */
    static class OwnInterrupt implements Probe.App {
        @Override public void run(Probe probe) {
            new Thread(((SharedLock) probe.thing).after(() -> {})) {
                @Override public void interrupt() {
                    super.interrupt();
                    if (Thread.currentThread() != this)
                        return; // a kick
                    probe.ready.incrementAndGet();
                    if (probe.count != 0)
                        throw new IllegalStateException();
                    while (Busy.yes)
                        Busy.i++;
                }
            }.start();
        }
    }

    /** Tasks that work and wait in every pool. */
    static class Busy implements Probe.App {
        static volatile boolean yes = true;
        static int i;

        @Override public void run(Probe probe) throws Exception {
            for (Services service : EnumSet.of(Services.COMMON_POOL, Services.OR_TIMEOUT, Services.ASYNCHRONOUS_FILE, Services.OKIO_TIMEOUT))
                service.run(() -> new OwnSelector(probe).select());
            ForkJoinPool.commonPool().execute(() -> {
                probe.ready.incrementAndGet();
                while (yes)
                    i++;
            });
            ForkJoinPool.commonPool().execute(new Services.Join(() -> insist(probe)));
            probe.count = 8;
            ForkJoinPool.commonPool().execute(new Services.JoinForever(() -> probe.go = true));
            ForkJoinPool.commonPool().execute(() -> joinOthers(probe));
            new Thread(() -> insist(probe)).start();
        }

        /** Its worker has done its own parts of a stream and joins one that another worker is in. */
        private static void joinOthers(Probe probe) {
            Thread joins = Thread.currentThread();
            CountDownLatch taken = new CountDownLatch(1);
            IntStream.range(0, 64).parallel().forEach(n -> {
                if (Thread.currentThread() != joins) {
                    taken.countDown();
                    insist(probe);
                }
                try {
                    taken.await();
                } catch (InterruptedException e) {
                    probe.say("interrupted");
                }
            });
        }
    }

    /** The run's handler, which has a finalizer: the VM's list of those leads to the run and back to it. */
    static class KeepsItself implements Probe.App, Thread.UncaughtExceptionHandler {
        @Override public void run(Probe probe) {
            Thread.setDefaultUncaughtExceptionHandler(new KeepsItself()); // made on a thread of the run
        }

        @Override public void uncaughtException(Thread thread, Throwable e) {}

        @Override protected void finalize() {}
    }

    /** Waits for tasks outside a pool: the caller has to find them in its own run's. */
    static class Tasks implements Probe.App {
        static class Sum extends RecursiveTask<Integer> {
            final int n;

            Sum(int n) {
                this.n = n;
            }

            @Override protected Integer compute() {
                if (n < 2)
                    return n;
                Sum less = new Sum(n - 1);
                less.fork();
                return n + less.join();
            }
        }

        static class Half extends CountedCompleter<Object> {
            static int ran;

            @Override public void compute() {
                ran++;
                tryComplete();
            }
        }

        @Override public void run(Probe probe) throws Exception {
            probe.say("join " + new Sum(10).fork().join());
            probe.say("get " + new Sum(10).fork().get());
            probe.say("get in time " + new Sum(10).fork().get(20, TimeUnit.SECONDS));
            ForkJoinTask<Integer> task = new Sum(10).fork();
            boolean mine = task.tryUnfork();
            if (!mine)
                task.join();
            probe.say(mine || probe.thing != null ? "unforked" : "NOT UNFORKED"); // a worker may have it
            Half half = new Half();
            half.fork();
            half.helpComplete(1);
            half.join();
            probe.say("completed " + Half.ran);
            probe.say("stream " + IntStream.range(0, 1000).parallel().sum());
            probe.count = 1;
        }
    }

    /** Things of the app's classes that stay in the services when it ends. */
    static class Leaves implements Probe.App {
        static class OwnTask extends ForkJoinTask<Object> {
            private final Probe probe;

            OwnTask(Probe probe) {
                this.probe = probe;
            }

            @Override public boolean cancel(boolean mayInterruptIfRunning) {
                probe.say("cancelled on " + Thread.currentThread());
                return super.cancel(mayInterruptIfRunning);
            }

            @Override protected boolean exec() {
                probe.say("task ran");
                return true;
            }

            @Override public Object getRawResult() {
                return null;
            }

            @Override protected void setRawResult(Object value) {}
        }

        @Override public void run(Probe probe) throws Exception {
            OkHttpClient client = client(new Socket() {
                @Override public synchronized void close() throws IOException {
                    probe.say("socket closed on " + Thread.currentThread());
                    super.close();
                }
            });
            get(client, probe.thing);
            probe.count = com.android.okhttp.ConnectionPool.getDefault().getConnectionCount();
            CompletableFuture.delayedExecutor(1, TimeUnit.HOURS).execute(() -> {});
            ForkJoinPool.commonPool().execute(new OwnTask(probe));
            new Thread(() -> insist(probe)).start();
        }
    }

    /** The first connection has this socket, later ones have others. */
    static OkHttpClient client(Socket first) {
        return new OkHttpClient().setSocketFactory(new SocketFactory() {
            Socket next = first;

            @Override public Socket createSocket() {
                Socket socket = next;
                next = new Socket();
                return socket;
            }

            @Override public Socket createSocket(String host, int port) {
                throw new UnsupportedOperationException();
            }

            @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) {
                throw new UnsupportedOperationException();
            }

            @Override public Socket createSocket(InetAddress host, int port) {
                throw new UnsupportedOperationException();
            }

            @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
                throw new UnsupportedOperationException();
            }
        });
    }

    static void get(OkHttpClient client, Object url) throws IOException {
        Server.read(new OkUrlFactory(client).open((URL) url));
    }

    /** The pool asks its idle connection's socket, and that waits in a native method for the byte Main writes. */
    static class Hangs implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            boolean[] idle = new boolean[1];
            OkHttpClient client = client(new Socket() {
                @Override public boolean isClosed() {
                    if (idle[0]) {
                        probe.ready.incrementAndGet();
                        try {
                            Os.read((FileDescriptor) probe.lock, new byte[1], 0, 1);
                        } catch (Exception e) {
                            probe.say("threw " + e);
                        }
                    }
                    return super.isClosed();
                }
            });
            get(client, probe.thing);
            idle[0] = true;
            get(client, probe.thing);
        }
    }
}
