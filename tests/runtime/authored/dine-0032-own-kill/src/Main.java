// SPDX-License-Identifier: MIT
import android.system.Os;
import android.system.OsConstants;
import dalvik.system.BlockGuard;
import java.util.concurrent.atomic.AtomicInteger;
import libcore.io.IoUtils;

public class Main extends Embedder {
    static final boolean DARWIN = Os.uname().sysname.equals("Darwin");
    static final String NAMESPACE = "/proc/self/ns/pid";
    static final int OWN_THREAD = Integer.MIN_VALUE;
    static final int[] SPARED = {0, OsConstants.SIGQUIT, OsConstants.SIGUSR1, OsConstants.SIGPIPE, OsConstants.SIGCHLD,
            OsConstants.SIGCONT, OsConstants.SIGURG, OsConstants.SIGWINCH, -1, 1000};
    static final int[] STOPPING = {OsConstants.SIGSTOP, OsConstants.SIGTSTP, OsConstants.SIGTTIN, OsConstants.SIGTTOU};

    public static void main(String[] args) throws Exception {
        begin("ownkill", app -> {});
        if (args.length == 2) {
            child(args[1]);
            return;
        }
        // Dine on the phone can't start processes.
        Hooks.Child[] children = DARWIN ? new Hooks.Child[0] : new Hooks.Child[] {
            new Hooks.Child("of no app", "-Xone-process"),
            new Hooks.Child("no exit hook", "-Xone-process"),
            new Hooks.Child("one app"),
            new Hooks.Child(new String[] {"bwrap", "--unshare-pid", "--die-with-parent", "--dev-bind", "/", "/", "--proc",
                    "/proc"}, "to all", "-Xone-process", "-Dhost.namespace=" + Os.readlink(NAMESPACE)),
        };
        Hooks.set(true, true, false);
        // a group of its own, for a kill that gets through
        int pid = Os.getpid();
        if (Os.getpgid(0) != pid)
            Os.setpgid(0, 0);
        int[] targets = {pid, 0, -pid};
        String[] names = {"pid", "0", "group"};
        for (int i = 0; i < targets.length; i++) {
            ends(names[i], targets[i], OsConstants.SIGTERM);
            ends(names[i], targets[i], OsConstants.SIGKILL);
        }
        for (int signal : new int[] {OsConstants.SIGHUP, OsConstants.SIGINT, OsConstants.SIGILL, OsConstants.SIGTRAP,
                OsConstants.SIGABRT, OsConstants.SIGBUS, OsConstants.SIGFPE, OsConstants.SIGSEGV, OsConstants.SIGUSR2,
                OsConstants.SIGALRM, OsConstants.SIGXCPU, OsConstants.SIGXFSZ, OsConstants.SIGVTALRM, OsConstants.SIGPROF,
                OsConstants.SIGSYS, OsConstants.SIGIO})
            ends("signal " + signal, pid, signal);
        kills(pid, SPARED).report();
        kills(pid, STOPPING).report();
        Hooks.none("no exit");
        if (!DARWIN)
            onLinux(pid);
        for (Hooks.Child child : children)
            child.report();
        end();
    }

    static void onLinux(int pid) throws Exception {
        ends("a thread's id", OWN_THREAD, OsConstants.SIGTERM);
        for (int signal : new int[] {OsConstants.SIGSTKFLT, OsConstants.SIGPWR, OsConstants.SIGRTMIN, OsConstants.SIGRTMAX})
            ends("signal " + signal, pid, signal);
        Process other = new ProcessBuilder("sleep", "60").start();
        kills(0, SPARED).report();
        kills(-pid, SPARED).report();
        reached(other);
        AtomicInteger blamed = new AtomicInteger();
        BlockGuard.setThreadPolicy(new Blames(blamed));
        Os.kill(pidOf(other), 0);
        BlockGuard.setThreadPolicy(BlockGuard.LAX_POLICY);
        System.out.println("disk use that a strict policy sees: " + blamed);
        kills(pidOf(other), OsConstants.SIGTERM).report();
        System.out.println("another process: " + other.waitFor());
        Hooks.none("no exit");
    }

    static class Blames implements BlockGuard.Policy {
        final AtomicInteger blamed;

        Blames(AtomicInteger blamed) {
            this.blamed = blamed;
        }

        @Override public void onWriteToDisk() { blamed.incrementAndGet(); }
        @Override public void onReadFromDisk() { blamed.incrementAndGet(); }
        @Override public void onNetwork() { blamed.incrementAndGet(); }
        @Override public void onUnbufferedIO() { blamed.incrementAndGet(); }
        @Override public int getPolicyMask() { return 0; }
    }

    static int pidOf(Process process) throws Exception {
        java.lang.reflect.Field field = process.getClass().getDeclaredField("pid");
        field.setAccessible(true);
        return field.getInt(process);
    }

    /** ART's own signals stay pending in it: it inherits the mask of the thread that starts it. */
    static void reached(Process process) throws Exception {
        for (String line : IoUtils.readFileAsString("/proc/" + pidOf(process) + "/status").split("\n")) {
            if (line.startsWith("ShdPnd:") || line.startsWith("SigBlk:"))
                System.out.println("another process, " + line.replaceAll("\\s+", " "));
        }
    }

    /** In a process namespace of its own: outside one, a -1 that gets through ends all that the user runs. */
    static void toAll() throws Exception {
        String host = System.getProperty("host.namespace");
        if (host == null || !host.startsWith("pid:[") || host.equals(Os.readlink(NAMESPACE)))
            throw new IllegalStateException("not in a namespace of its own");
        Hooks.set(true, true, false);
        Process other = new ProcessBuilder("sleep", "60").start();
        ends("all", -1, OsConstants.SIGTERM);
        ends("all", -1, OsConstants.SIGKILL);
        kills(-1, SPARED).report();
        kills(-1, STOPPING).report();
        reached(other);
        Os.kill(-1, OsConstants.SIGTERM);
    }

    static void ends(String what, int target, int signal) throws Exception {
        Run a = kills(target, signal);
        Hooks.next(what, a);
        a.report();
    }

    /** Where the signal goes to the process. */
    static void child(String name) throws Exception {
        if (!name.equals("no exit hook"))
            Hooks.set(true, true, true);
        if (name.equals("to all")) {
            toAll();
        } else if (name.equals("of no app")) {
            Os.kill(Os.getpid(), OsConstants.SIGTERM);
        } else {
            kills(Os.getpid(), OsConstants.SIGTERM);
        }
        Thread.sleep(10_000);
        System.out.println("STILL THERE");
        Runtime.getRuntime().halt(98);
    }

    static Run kills(int target, int... signals) throws Exception {
        Run a = run("Kills");
        a.probe.count = target;
        a.probe.thing = signals;
        return a.start().ready(1);
    }
}
