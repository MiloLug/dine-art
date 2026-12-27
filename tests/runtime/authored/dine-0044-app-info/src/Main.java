// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import dalvik.system.VMRuntime;
import java.io.ObjectStreamClass;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public class Main extends Embedder {
    static native boolean setInfo(ThreadGroup group, int targetSdk, String packageName, String dataDir);

    public static void main(String[] args) throws Exception {
        begin("appinfo", app -> {});
        Run old = app("old", 21), current = app("current", 30), none = new Run("Asks");
        for (Run run : new Run[] {old, current, none})
            System.out.println(run.probe.thing + " " + run.start().joined().said());
        Probe ofVm = new Probe();
        ((Probe.App) new PathClassLoader(CODE, Main.class.getClassLoader()).loadClass("Apps$Asks").newInstance()).run(ofVm);
        System.out.println("the VM [" + ofVm.said() + "]");

        // who asks first
        String[] shared = {"SharedSerial", "SharedSerial$Second"};
        System.out.println("shared classes, first used by old: " + asVm(old, shared[0]) + ", " + asVm(current, shared[0])
                + "; by current: " + asVm(current, shared[1]) + ", " + asVm(old, shared[1]));
        Object ofShared = on(old, () -> checksAccess(Class.forName("SharedRefers")));
        System.out.println("access checks: old " + refers(old) + ", current " + refers(current) + ", none "
                + refers(none) + ", a shared class that old used first " + ofShared);

        System.out.println("package and directory: " + text(old, "packageName") + ", " + text(old, "dataDirectory")
                + "; " + text(none, "packageName") + ", " + text(none, "dataDirectory"));
        old.thread(() -> {
            VMRuntime.getRuntime().setTargetSdkVersion(26);
            VMRuntime.setProcessPackageName("new.name");
            VMRuntime.setProcessDataDirectory("/new");
        }).joined();
        System.out.println("set by the run: " + target(old) + ", " + text(old, "packageName") + ", "
                + text(old, "dataDirectory") + "; the others " + target(current) + ", " + target(none) + ", " + target(null));
        VMRuntime.getRuntime().setTargetSdkVersion(27);
        System.out.println("set by the VM: " + target(old) + ", " + target(current) + ", " + target(none) + ", " + target(null));
        System.out.println("a group of no app: " + setInfo(OUTSIDE, 21, null, null));
        end();
    }

    static Run app(String name, int target) {
        Run run = new Run("Asks");
        run.probe.thing = name;
        if (!setInfo(run.group, target, "of." + name, "/data/" + name))
            System.out.println("NOT SET");
        return run;
    }

    static Object on(Run run, java.util.concurrent.Callable<Object> get) throws Exception {
        if (run == null)
            return get.call();
        Object[] got = new Object[1];
        run.thread(() -> got[0] = get.call()).joined();
        return got[0];
    }

    /** Whether run finds the serialVersionUID that a thread of no app computes for the same class. */
    static String asVm(Run run, String name) throws Exception {
        String jar = System.getProperty("java.class.path");
        Class<?> copy = Class.forName(name, false, new PathClassLoader(jar, Object.class.getClassLoader()));
        long wanted = ObjectStreamClass.lookup(copy).getSerialVersionUID();
        Object found = on(run, () -> ObjectStreamClass.lookup(Class.forName(name)).getSerialVersionUID());
        return found.equals(wanted) ? "as the VM's" : "NOT THE VM'S";
    }

    static Object refers(Run run) throws Exception {
        return on(run, () -> checksAccess(run.loader.loadClass("Refers")));
    }

    /** Whether c's code runs with access checks, which the verifier asks for from target 28 on. */
    static boolean checksAccess(Class<?> c) throws Exception {
        Method check = c.getMethod("check", Object.class);
        try {
            check.invoke(null, "");
        } catch (java.lang.reflect.InvocationTargetException e) {
            // Missing
        }
        Field flags = java.lang.reflect.Executable.class.getDeclaredField("accessFlags");
        flags.setAccessible(true);
        return (flags.getInt(c.getMethod("check", Object.class)) & 0x80000) == 0; // kAccSkipAccessChecks
    }

    static Object text(Run run, String name) throws Exception {
        Field field = run.domain.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(run.domain);
    }

    static Object target(Run run) throws Exception {
        return on(run, () -> VMRuntime.getRuntime().getTargetSdkVersion());
    }
}
