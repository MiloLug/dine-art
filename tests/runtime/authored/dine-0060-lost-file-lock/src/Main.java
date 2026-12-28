// SPDX-License-Identifier: MIT
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.Channel;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;
import java.util.Collection;

public class Main extends TwoRuns {
    static File file;

    static FileChannel open() throws IOException {
        return FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    static AsynchronousFileChannel openAsync() throws IOException {
        return AsynchronousFileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    static String lock() throws IOException {
        try (FileChannel channel = open(); FileLock lock = channel.tryLock()) {
            return lock == null ? "null" : "locked";
        } catch (OverlappingFileLockException e) {
            return "refused";
        }
    }

    static void collect() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
        }
    }

    static void dropped(String what, Get<? extends Channel> locked) throws Exception {
        twoNew();
        Channel channel = on(a, locked);
        collect();
        String open = on(b, Main::lock);
        call(a, channel::close);
        System.out.println(what + ": b is " + open + ", after a's close " + on(b, Main::lock));
    }

    static int held(FileChannel channel) throws Exception {
        Field table = channel.getClass().getDeclaredField("fileLockTable");
        table.setAccessible(true);
        Field held = table.get(channel).getClass().getDeclaredField("held");
        held.setAccessible(true);
        return ((Collection<?>) held.get(table.get(channel))).size();
    }

    static void manyRegions() throws Exception {
        try (FileChannel channel = open()) {
            FileLock kept = channel.lock(0, 1, false);
            for (int i = 1; i <= 5000; i++)
                channel.lock(i, 1, i % 2 == 0).release();
            System.out.print("5000 regions locked and released: the channel holds " + held(channel));
            kept.release();
            System.out.println(", then " + held(channel));
        }
    }

    public static void main(String[] args) throws Exception {
        begin("filelocks", app -> {});
        file = File.createTempFile("lost", ".lock");
        try {
            rows();
        } finally {
            file.delete();
        }
        end();
    }

    static void rows() throws Exception {
        dropped("a channel's lock", () -> {
            FileChannel channel = open();
            channel.tryLock();
            return channel;
        });
        dropped("an asynchronous channel's", () -> {
            AsynchronousFileChannel channel = openAsync();
            channel.tryLock();
            return channel;
        });
        manyRegions();
    }
}
