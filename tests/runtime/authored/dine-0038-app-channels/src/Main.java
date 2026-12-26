// SPDX-License-Identifier: MIT
import java.io.File;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.ShutdownChannelGroupException;
import java.nio.channels.SocketChannel;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class Main extends Embedder {
    public static void main(String[] args) throws Exception {
        begin("appchannels", app -> {});
        warmUp();
        String only = System.getProperty("only");
        if (only != null) {
            Main.class.getDeclaredMethod(only).invoke(null);
        } else {
            groups();
            failingHandlers();
            appCloses();
            endsInStart();
            pendingHandlers();
            lateEvent();
            watchServices();
            others();
            afterTheEnd();
        }
        end();
    }

    /** Opens whatever stays open in the VM, before descriptors are compared. */
    static void warmUp() throws Exception {
        AsynchronousChannelGroup group = AsynchronousChannelGroup.withFixedThreadPool(1, Executors.defaultThreadFactory());
        AsynchronousSocketChannel.open(group).close();
        group.shutdownNow();
        AsynchronousSocketChannel.open().close(); // the VM's own default group
        WATCHED.toPath().getFileSystem().newWatchService().close();
    }

    public static final File WATCHED = new File(System.getProperty("java.io.tmpdir"));

    /** What the process has open, by kind. */
    static Map<String, Integer> descriptors() {
        Map<String, Integer> count = new TreeMap<>();
        for (File file : new File("/proc/self/fd").listFiles()) {
            try {
                String kind = Files.readSymbolicLink(file.toPath()).toString().replaceAll("\\d+", "N");
                if (kind.startsWith("socket") || kind.startsWith("anon_inode"))
                    count.merge(kind, 1, Integer::sum);
            } catch (java.io.IOException e) {
                // the listing's own
            }
        }
        return count;
    }

    static void sameDescriptors(String what, Map<String, Integer> before) throws InterruptedException {
        if (!await(5, () -> descriptors().equals(before)))
            System.out.println(what + ": DESCRIPTORS " + descriptors() + ", before " + before);
    }

    static Run close(Run run) {
        run.stop().domain.closeServices();
        return run;
    }

    /** The default group and two of the app's own, idle and with a handler that runs. */
    static void groups() throws Exception {
        Map<String, Integer> before = descriptors();
        for (String name : new String[] {"DefaultGroup", "FixedGroup", "CachedGroup"}) {
            Run a = run(name).start().ready(2);
            int threads = a.threads();
            System.out.println(name + ": handlers " + a.probe.said() + (threads > 1 ? "" : ", THREADS " + threads));
            close(a).report(false);
        }
        sameDescriptors("groups", before);
    }

    /** Handlers that threw were replaced by others, whose number the group has to know. */
    static void failingHandlers() throws Exception {
        Map<String, Integer> before = descriptors();
        Run a = run("Failing").start().ready(3);
        await(10, () -> uncaught.get() == 2);
        uncaught.set(0);
        close(a).report(false);
        sameDescriptors("failingHandlers", before);
    }

    static void appCloses() throws Exception {
        Map<String, Integer> before = descriptors();
        Run a = run("Closes").start().ready(1);
        sameDescriptors("the app's own shutdown", before);
        close(a).report(false);
        sameDescriptors("Closes", before);
    }

    /** The run ends while the group starts its threads. */
    static void endsInStart() throws Exception {
        Map<String, Integer> before = descriptors();
        for (int handlers = 0; handlers < 3; handlers++) {
            Run a = run("Starts");
            a.probe.count = handlers;
            close(a.start().ready(1)).report(false);
        }
        sameDescriptors("endsInStart", before);
        thirtyStart("endsInStart", () -> {
            AsynchronousChannelGroup.withFixedThreadPool(2, Executors.defaultThreadFactory());
            AsynchronousChannelGroup.withFixedThreadPool(2, Executors.defaultThreadFactory());
        });
        sameDescriptors("groups that start", before);
    }

    /** 30 runs, each ended a little later in body than the one before. */
    static void thirtyStart(String what, Body body) throws Exception {
        List<Run> runs = new ArrayList<>();
        for (int n = 0; n < 30; n++) {
            Run a = new Run("a");
            a.thread(() -> {
                a.probe.ready.incrementAndGet();
                try {
                    body.run();
                } catch (ShutdownChannelGroupException | ClosedWatchServiceException | IllegalThreadStateException e) {
                    // the run has ended
                }
            }).ready(1);
            Thread.sleep(0, n * 30_000);
            runs.add(close(a));
        }
        for (Run a : runs)
            if (!a.ends(20))
                System.out.println(what + ": STILL THERE");
    }

    /** What a finalizer does with a channel of a run that has ended. */
    static void pendingHandlers() throws Exception {
        Map<String, Integer> before = descriptors();
        for (String name : new String[] {"Pending", "PendingInOwnPool"}) {
            Run a = run(name).start().ready(1);
            close(a).report(false);
            for (Object channel : (Object[]) a.probe.thing) {
                Method finalize = channel.getClass().getDeclaredMethod("finalize");
                finalize.setAccessible(true);
                try {
                    finalize.invoke(channel);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    if (!(e.getCause() instanceof ShutdownChannelGroupException))
                        System.out.println(name + ": " + e.getCause());
                }
            }
            Thread.sleep(100);
            System.out.println(name + ": later [" + a.probe.said() + "]");
        }
        sameDescriptors("pendingHandlers", before);
    }

    /** A connection comes between the stop and the close: the group's own thread can't give it to the app's pool. */
    static void lateEvent() throws Exception {
        Map<String, Integer> before = descriptors();
        connectLate();
        if (!await(5, () -> descriptors().get(EPOLL).equals(before.get(EPOLL))))
            System.out.println("lateEvent: THE PORT IS OPEN");
        // the rest is the finalizers', which nobody of the run is left to run
        await(5, () -> {
            Runtime.getRuntime().gc();
            return descriptors().equals(before);
        });
        sameDescriptors("lateEvent", before);
    }

    // a method of its own: main's frame would keep the channels
    static void connectLate() throws Exception {
        Run a = run("PendingInOwnPool").start().ready(1);
        AsynchronousServerSocketChannel server = (AsynchronousServerSocketChannel) ((Object[]) a.probe.thing)[1];
        SocketAddress address = server.getLocalAddress();
        a.stop();
        try (SocketChannel client = SocketChannel.open(address)) {
            Thread.sleep(200);
            a.domain.closeServices();
            a.report(false);
        }
    }

    static final String EPOLL = "anon_inode:[eventpoll]";

    static void watchServices() throws Exception {
        Map<String, Integer> before = descriptors();
        Run a = run("Watches").start().ready(2);
        close(a).report(false);
        sameDescriptors("watchServices", before);
        thirtyStart("watchServices", () -> WATCHED.toPath().getFileSystem().newWatchService());
        sameDescriptors("watchServices that start", before);
    }

    /** A read of another run, and one of no app, waits through the end and is answered. */
    static void others() throws Exception {
        AsynchronousServerSocketChannel server =
                AsynchronousServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        Run a = run("DefaultGroup"), b = new Run("b");
        AtomicInteger own = new AtomicInteger(), all = new AtomicInteger();
        AsynchronousSocketChannel[] clients = new AsynchronousSocketChannel[2];
        for (Run user : new Run[] {b, null}) {
            Body body = () -> {
                AsynchronousSocketChannel client = AsynchronousSocketChannel.open();
                clients[user == null ? 1 : 0] = client;
                client.connect(server.getLocalAddress()).get();
                client.read(ByteBuffer.allocate(1), null, new CompletionHandler<Integer, Object>() {
                    @Override public void completed(Integer read, Object attachment) {
                        if (Thread.currentCleanupDomain() == (user == null ? null : user.domain))
                            own.incrementAndGet();
                        all.incrementAndGet();
                    }

                    @Override public void failed(Throwable e, Object attachment) {
                        System.out.println("others: " + e);
                        all.incrementAndGet();
                    }
                });
            };
            if (user == null)
                body.run();
            else
                user.thread(() -> {
                    body.run();
                    user.probe.ready.incrementAndGet();
                }).ready(1);
        }
        a.start().ready(2);
        close(a).report(false);
        for (int n = 0; n < 2; n++)
            server.accept().get().write(ByteBuffer.wrap(new byte[1])).get();
        await(10, () -> all.get() == 2);
        System.out.println("others: " + own + " answered on their own threads");
        close(b).report(false);
        for (AsynchronousSocketChannel client : clients)
            client.close();
        server.close();
    }

    static void afterTheEnd() throws Exception {
        Map<String, Integer> before = descriptors();
        Run a = new Run("a");
        a.thread(() -> {
            a.probe.untilGo();
            Body[] bodies = {
                () -> AsynchronousChannelGroup.withFixedThreadPool(1, Executors.defaultThreadFactory()),
                AsynchronousSocketChannel::open,
                () -> WATCHED.toPath().getFileSystem().newWatchService(),
            };
            for (Body body : bodies) {
                try {
                    body.run();
                    a.probe.say("OPENED");
                } catch (ShutdownChannelGroupException | ClosedWatchServiceException e) {
                    a.probe.say("closed");
                } catch (Throwable e) {
                    a.probe.say("THREW " + e);
                }
            }
        }).ready(1);
        close(a);
        a.probe.go = true;
        a.report(false);
        sameDescriptors("afterTheEnd", before);
    }
}
