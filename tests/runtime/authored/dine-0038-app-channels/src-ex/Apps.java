// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One class per case. A frame that should have ended says so when it goes on. */
public class Apps {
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

    /** Closes the channel that was accepted; then gets null, or what the operation failed with. */
    static <T> CompletionHandler<T, Object> handler(Consumer<Throwable> then) {
        return new CompletionHandler<T, Object>() {
            @Override public void completed(T result, Object attachment) {
                try {
                    if (result instanceof AsynchronousSocketChannel)
                        ((AsynchronousSocketChannel) result).close();
                } catch (IOException e) {
                    then.accept(e);
                    return;
                }
                then.accept(null);
            }

            @Override public void failed(Throwable e, Object attachment) {
                then.accept(e);
            }
        };
    }

    static AsynchronousServerSocketChannel server(AsynchronousChannelGroup group) throws Exception {
        return AsynchronousServerSocketChannel.open(group).bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
    }

    /** One handler has run, another stays in the app's code, the group's other threads wait. */
    static void use(Probe probe, AsynchronousChannelGroup group) throws Exception {
        AsynchronousServerSocketChannel server = server(group);
        ThreadGroup mine = Thread.currentThread().getThreadGroup();
        CountDownLatch called = new CountDownLatch(1);
        AsynchronousSocketChannel client = AsynchronousSocketChannel.open(group);
        client.connect(server.getLocalAddress(), null, handler(e -> {
            probe.say(e == null && Thread.currentThread().getThreadGroup() == mine ? "on its threads" : "WRONG " + e);
            called.countDown();
        }));
        called.await();
        server.accept(null, handler(e -> insist(probe)));
        client.close();
        server.close();
        probe.ready.incrementAndGet();
    }

    static class DefaultGroup implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            use(probe, null);
        }
    }

    static class FixedGroup implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            use(probe, AsynchronousChannelGroup.withFixedThreadPool(3, Executors.defaultThreadFactory()));
        }
    }

    static class CachedGroup implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            use(probe, AsynchronousChannelGroup.withCachedThreadPool(Executors.newCachedThreadPool(), 2));
        }
    }

    static class Failing implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            AsynchronousChannelGroup group = AsynchronousChannelGroup.withFixedThreadPool(2, Executors.defaultThreadFactory());
            AsynchronousServerSocketChannel server = server(group);
            AsynchronousSocketChannel[] clients = new AsynchronousSocketChannel[2];
            for (int n = 0; n < 2; n++) {
                AsynchronousSocketChannel client = AsynchronousSocketChannel.open(group);
                clients[n] = client;
                client.connect(server.getLocalAddress(), null, handler(e -> {
                    probe.ready.incrementAndGet();
                    throw new IllegalStateException("on purpose");
                }));
                server.accept().get().close();
            }
            while (probe.ready.get() < 2)
                Thread.sleep(1);
            for (AsynchronousSocketChannel client : clients)
                client.close();
            server.close();
            probe.ready.incrementAndGet();
        }
    }

    static class Closes implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            AsynchronousChannelGroup group = AsynchronousChannelGroup.withFixedThreadPool(2, Executors.defaultThreadFactory());
            server(group).close();
            group.shutdown();
            group.awaitTermination(10, TimeUnit.SECONDS);
            probe.ready.incrementAndGet();
        }
    }

    /** The group asks for its threads; after the first few the app's factory waits. */
    static class Starts implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            int[] made = new int[1];
            new Thread(() -> {
                try {
                    AsynchronousChannelGroup.withFixedThreadPool(4, body -> {
                        if (made[0]++ == probe.count)
                            insist(probe);
                        return new Thread(body);
                    });
                } catch (IOException e) {
                    probe.say("threw " + e);
                }
            }).start();
        }
    }

    static void pending(Probe probe, AsynchronousChannelGroup group) throws Exception {
        AsynchronousServerSocketChannel server = server(group);
        AsynchronousSocketChannel client = AsynchronousSocketChannel.open(group);
        client.connect(server.getLocalAddress()).get();
        AsynchronousSocketChannel accepted = server.accept().get();
        client.read(ByteBuffer.allocate(1), null, handler(e -> probe.say("READ HANDLER " + e)));
        server.accept(null, handler(e -> probe.say("ACCEPT HANDLER " + e)));
        probe.thing = new Object[] {client, server, accepted};
        probe.ready.incrementAndGet();
    }

    static class Pending implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            pending(probe, null);
        }
    }

    static class PendingInOwnPool implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            ExecutorService pool = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60, TimeUnit.SECONDS, new SynchronousQueue<>()) {
                @Override public void shutdown() {
                    probe.say("SHUTDOWN");
                    super.shutdown();
                }

                @Override public void execute(Runnable task) {
                    if (probe.ready.get() != 0)
                        probe.say("EXECUTE");
                    super.execute(task);
                }
            };
            AsynchronousChannelGroup group = AsynchronousChannelGroup.withCachedThreadPool(pool, 1);
            pending(probe, group);
            group.shutdown(); // goes on when the last channel is closed
        }
    }

    static class Watches implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            for (int n = 0; n < 2; n++) {
                WatchService service = Main.WATCHED.toPath().getFileSystem().newWatchService();
                Main.WATCHED.toPath().register(service, StandardWatchEventKinds.ENTRY_DELETE);
                new Thread(() -> {
                    probe.ready.incrementAndGet();
                    try {
                        service.take();
                        probe.say("TOOK");
                    } catch (InterruptedException e) {
                        probe.say("interrupted");
                    }
                }).start();
            }
        }
    }
}
