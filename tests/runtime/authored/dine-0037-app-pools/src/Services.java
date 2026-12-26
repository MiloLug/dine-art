// SPDX-License-Identifier: MIT
import com.android.okhttp.okio.AsyncTimeout;
import java.io.File;
import java.lang.ref.PerApp;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.CompletionHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** The shared services that run a task for whoever calls. */
public enum Services {
    COMMON_POOL("java.util.concurrent.ForkJoinPool", "COMMON") {
        @Override public void run(Runnable task) {
            ForkJoinPool.commonPool().execute(task);
        }
    },
    PARALLEL_STREAM("java.util.concurrent.ForkJoinPool", "COMMON") {
        @Override public void run(Runnable task) { // on the caller too
            IntStream.range(0, 64).parallel().forEach(n -> task.run());
        }
    },
    SUPPLY_ASYNC("java.util.concurrent.ForkJoinPool", "COMMON") {
        @Override public void run(Runnable task) {
            CompletableFuture.supplyAsync(() -> {
                task.run();
                return null;
            });
        }
    },
    DELAYED_EXECUTOR("java.util.concurrent.CompletableFuture$Delayer", "DELAYER") {
        @Override public void run(Runnable task) {
            CompletableFuture.delayedExecutor(1, TimeUnit.MILLISECONDS, Runnable::run).execute(task);
        }
    },
    OR_TIMEOUT("java.util.concurrent.CompletableFuture$Delayer", "DELAYER") {
        @Override public void run(Runnable task) {
            CompletableFuture<Object> late = new CompletableFuture<>();
            late.whenComplete((value, e) -> task.run());
            late.orTimeout(1, TimeUnit.MILLISECONDS);
        }
    },
    ASYNCHRONOUS_FILE("sun.nio.ch.SimpleAsynchronousFileChannelImpl", "DEFAULT_EXECUTOR") {
        @Override public void run(Runnable task) throws Exception {
            AsynchronousFileChannel.open(FILE).read(ByteBuffer.allocate(1), 0, null, new CompletionHandler<Integer, Object>() {
                @Override public void completed(Integer read, Object attachment) {
                    task.run();
                }

                @Override public void failed(Throwable e, Object attachment) {
                    System.out.println("read failed: " + e);
                }
            });
        }
    },
    OKIO_TIMEOUT("com.android.okhttp.okio.AsyncTimeout", "QUEUE") {
        @Override public void run(Runnable task) {
            timeout(1, task).enter();
        }
    };

    static final Path FILE = file();

    private final String holder, field;

    Services(String holder, String field) {
        this.holder = holder;
        this.field = field;
    }

    /** task runs on a thread of the service that the calling thread gets. */
    public abstract void run(Runnable task) throws Exception;

    /** The service that the calling thread gets. */
    Object instance() {
        return instance(holder, field);
    }

    static Object instance(String holder, String field) {
        try {
            Field perApp = Class.forName(holder).getDeclaredField(field);
            perApp.setAccessible(true);
            return ((PerApp<?>) perApp.get(null)).get();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Joins body, which another worker runs: a wait with no frame of an app. */
    public static class Join extends RecursiveAction {
        private final Runnable body;

        public Join(Runnable body) {
            this.body = body;
        }

        @Override protected void compute() {
            CountDownLatch taken = new CountDownLatch(1);
            ForkJoinTask<?> part = ForkJoinTask.adapt(() -> {
                taken.countDown();
                body.run();
            }).fork();
            try {
                taken.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            part.join();
        }
    }

    /** Joins tasks that nobody runs. The end of each other worker cancels one, that of the last leaves one. */
    public static class JoinForever extends RecursiveAction {
        private final Runnable first;

        public JoinForever(Runnable first) {
            this.first = first;
        }

        @Override protected void compute() {
            first.run();
            for (int n = 0; n < 1000; n++) {
                try {
                    ForkJoinTask.adapt(() -> {}).join();
                } catch (CancellationException e) {
                    // the next one
                }
            }
        }
    }

    static AsyncTimeout timeout(int millis, Runnable task) {
        AsyncTimeout timeout = new AsyncTimeout() {
            @Override protected void timedOut() {
                task.run();
            }
        };
        timeout.timeout(millis, TimeUnit.MILLISECONDS);
        return timeout;
    }

    private static Path file() {
        try {
            File file = File.createTempFile("pools", null);
            file.deleteOnExit();
            Files.write(file.toPath(), new byte[1]);
            return file.toPath();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
