// SPDX-License-Identifier: MIT
import java.io.BufferedReader;
import android.system.Os;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The embedder's hooks for exits and failures, and VMs of their own for what ends the process. */
public class Hooks {
    private static final String[] KINDS = {"uncaught", "timed out", "service lost"};

    /** echo: they only print a line, as in a VM that is about to end. */
    static native void set(boolean exit, boolean failed, boolean echo);
    static native long[] take(Object[] refs);
    /** The next call ends group's run; reads: then it calls read(). */
    static native void nextStops(ThreadGroup group, boolean reads);
    static native void nextThrows();

    static WeakReference<Object> channel;

    // Waits in a channel, which a kick of the stop closes.
    static void read() throws Exception {
        Pipe pipe = Pipe.open();
        channel = new WeakReference<>(pipe.source());
        Thread.interrupted(); // the stop's first one would close the channel at once
        pipe.source().read(ByteBuffer.allocate(1));
    }

    private static final class Call {
        final Object[] refs = new Object[3];
        final long[] values = take(refs);
    }

    private static final List<Call> calls = new ArrayList<>();

    private static Call taken(long tag) {
        for (Call call; (call = new Call()).values != null; )
            calls.add(call);
        for (Call call : calls)
            if (call.values[4] == tag) {
                calls.remove(call);
                return call;
            }
        return null;
    }

    /** Prints the next call from run, or from no app when run is null. */
    static void next(String what, Embedder.Run run) throws InterruptedException {
        Call[] found = new Call[1];
        if (!Embedder.await(30, () -> (found[0] = taken(run == null ? 0 : run.tag)) != null)) {
            System.out.println(what + ": NO CALL");
            return;
        }
        Object[] refs = found[0].refs;
        long[] values = found[0].values;
        String said;
        if (values[0] != 0) {
            said = (values[2] != 0 ? "exit(" : "halt(") + values[1] + ")" + (values[3] != 0 ? "" : ", may not wait")
                    + (refs[0] == null ? "" : ", handled " + text(refs[0]));
        } else {
            said = KINDS[(int) values[1]] + " " + text(refs[0]) + " in " + name(refs[1]);
        }
        System.out.println(what + ": " + said + (refs[2] == refs[1] ? "" : " on " + name(refs[2])));
    }

    /** Until there are n calls for next(). */
    static void await(int n) throws InterruptedException {
        Embedder.await(30, () -> {
            taken(-1);
            return calls.size() >= n;
        });
    }

    static void none(String what) {
        taken(-1);
        for (Call call : calls)
            System.out.println(what + ": CALLED " + Arrays.toString(call.values) + " WITH " + Arrays.toString(call.refs));
        calls.clear();
    }

    private static String name(Object thread) {
        return "\"" + ((Thread) thread).getName() + "\"";
    }

    private static String text(Object thrown) {
        try {
            return thrown.toString();
        } catch (Throwable e) {
            return thrown.getClass().getName();
        }
    }

    private static File errors;

    /** From here on what Java code writes to stderr is kept. */
    static void keepErrors() throws Exception {
        keep(FileDescriptor.err.getInt$()); // a duplicate of 2
    }

    /** The same for the log. */
    static void keepLog() throws Exception {
        keep(2);
    }

    private static void keep(int fd) throws Exception {
        errors = File.createTempFile("errors", null, new File("."));
        try (FileOutputStream out = new FileOutputStream(errors, true)) {
            Os.dup2(out.getFD(), fd);
        }
    }

    /** What stderr got since the last call, without the frames. */
    static void printErrors() throws Exception {
        for (String line : Files.readAllLines(errors.toPath()))
            if (!line.startsWith("\tat ") && !line.matches("[VDIWEF]/.*"))
                System.out.println("  err: " + line);
        new FileOutputStream(errors).close(); // the other appends
    }

    /** Waits until the log has a line that ends with end and prints it all, for a child's report. */
    static void passLog(String end) throws Exception {
        for (int i = 0; i < 2_000; i++, Thread.sleep(10)) {
            List<String> lines = Files.readAllLines(errors.toPath());
            for (String line : lines) {
                if (line.endsWith(end)) {
                    lines.forEach(System.out::println);
                    return;
                }
            }
        }
        System.out.println("NO " + end);
    }

    /** A VM of its own that runs Main with "child", name. */
    static class Child {
        final String name;
        final Process process;

        Child(String name, String... options) throws Exception {
            this(new String[0], name, options);
        }

        /** launcher: the command that starts the VM, before the VM's own */
        Child(String[] launcher, String name, String... options) throws Exception {
            this.name = name;
            String jar = System.getProperty("java.class.path");
            List<String> command = new ArrayList<>(Arrays.asList(launcher));
            command.addAll(Arrays.asList("dalvikvm", "-Xint", "-Xusejit:false", "-Xnorelocate",
                    "-Xcheck:jni", "-Djava.library.path=" + new File(jar).getAbsoluteFile().getParent()));
            command.addAll(Arrays.asList(options));
            command.addAll(Arrays.asList("-cp", jar, "Main", "child", name));
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().put("ANDROID_LOG_TAGS", "System:e *:f");
            process = builder.start();
        }

        void report() throws Exception {
            System.out.println("VM " + name);
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            for (String line; (line = reader.readLine()) != null; ) {
                // the log's lines have a prefix with the process id
                line = line.replaceFirst("^E/System *\\( *\\d+\\): ", "log: ");
                if (!line.startsWith("\t") && !line.startsWith("log: \t"))
                    System.out.println("  " + line);
            }
            System.out.println("  exit status: " + process.waitFor());
        }
    }
}
