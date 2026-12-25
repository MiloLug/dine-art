// SPDX-License-Identifier: MIT
import android.system.Os;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.time.ZoneId;
import java.util.TimeZone;
import org.apache.harmony.luni.internal.util.TimezoneGetter;

public class Main {
    static final String PROPERTY = "persist.sys.timezone";

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("child")) {
            child();
            return;
        }
        if (args.length > 0 && args[0].equals("bytes")) {
            print("  zone");
            return;
        }
        Os.setenv("TZ", "America/New_York", true);
        print("option");

        run("Europe/Kiev", "exec dalvikvm " + VM_OPTIONS + " child");

        // Bytes that aren't UTF-8, which Java can't put into TZ or a link: \377 is printf's.
        run("", "cp own \"$(printf 'own\\377')\"; ln -s \"$(printf '/foo/zoneinfo/\\377')\" bytes1; "
                + "ln -s \"$(printf '/\\377/zoneinfo/Europe/Kiev')\" bytes2");
        for (String value : new String[] {"Eur\\377", "/\\377/zoneinfo/Europe/Kiev", "$PWD/own\\377"}) {
            System.out.println("TZ=" + value);
            run("", "TZ=\"$(printf \"" + value + "\")\" exec dalvikvm -Xcheck:jni " + VM_OPTIONS + " bytes");
        }
        for (String link : new String[] {"bytes1", "bytes2"}) {
            System.out.println("link " + link);
            run(new File(link).getAbsolutePath(), "exec dalvikvm -Xcheck:jni " + VM_OPTIONS + " bytes");
        }
    }

    static final String VM_OPTIONS = "-Xint -Xusejit:false -Xnorelocate -cp \"$CLASSES\" Main";

    static void run(String tz, String command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", command);
        builder.environment().put("CLASSES", System.getProperty("java.class.path"));
        builder.environment().put("ANDROID_LOG_TAGS", "System:w *:f");
        builder.environment().put("TZ", tz);
        builder.redirectErrorStream(true);
        Process process = builder.start();
        BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
        for (String line; (line = reader.readLine()) != null; ) {
            // the log's lines have a prefix with the process id
            System.out.println(line.replaceFirst("^W/System *\\( *\\d+\\): ", "log: ")
                    .replace(new File("").getAbsolutePath(), "DIR"));
        }
        int status = process.waitFor();
        if (status != 0) {
            System.out.println("exit " + status);
        }
    }

    /** The zone that a new look at the host finds, as each of the three APIs has it. */
    static void print(String what) {
        TimeZone.setDefault(null);
        TimeZone zone = TimeZone.getDefault();
        System.out.println(what + ": " + zone.getID() + " " + zone.getRawOffset() / 60000);
        String icu = android.icu.util.TimeZone.getDefault().getID();
        String time = ZoneId.systemDefault().getId();
        if (!icu.equals(zone.getID()) || !time.equals(zone.getID())) {
            System.out.println("  android.icu has " + icu + ", java.time " + time);
        }
    }

    static void tz(String value) throws Exception {
        Os.setenv("TZ", value, true);
        print("TZ=" + value.replace(new File("").getAbsolutePath(), "DIR"));
    }

    static void property(String value) {
        System.setProperty(PROPERTY, value);
        print(PROPERTY + "=" + value);
    }

    static void child() throws Exception {
        print("start"); // TZ from the parent

        for (String value : new String[] {"America/New_York", ":Asia/Kolkata", "posix/Europe/Madrid",
                ":right/Europe/Madrid", "", ":", "UTC", "GMT", "GMT+0", "EST5EDT",
                "/usr/share/zoneinfo/Europe/Kiev", ":/usr/share/zoneinfo//posix/Asia/Tokyo"}) {
            tz(value);
        }

        String directory = new File("").getAbsolutePath();
        new File("tz/zoneinfo/Europe").mkdirs();
        new File("tz/zoneinfo/Europe/Kyiv").createNewFile();
        Os.symlink("Kyiv", "tz/zoneinfo/Europe/Kiev");
        new File("links").mkdir();
        Os.symlink(directory + "/links/link2", "links/link1");
        Os.symlink("link3", "links/link2");
        Os.symlink("../tz/zoneinfo/Europe/Kiev", "links/link3");
        tz(directory + "/links/link1");
        tz(":" + directory + "/links/link3");

        // unknown to ICU: a rule, a zone file of the host's own, junk
        for (String value : new String[] {"XYZ-5:45", "<-03>3",
                "XXX3YYY2,J1/0,J365/25" /* summer time all year */, "GMT+5", "ABC0:14:44", "XYZ-20", "XYZ0", "XYZ-5:45",
                "Mars/Olympus", "europe/madrid", "Etc/Unknown"}) {
            tz(value);
        }
        try (FileOutputStream out = new FileOutputStream("own")) {
            out.write(fixedZoneFile(-(9 * 3600 + 30 * 60)));
        }
        tz(":" + directory + "/own");
        Os.symlink("own", "ownlink");
        tz(directory + "/ownlink");
        Os.symlink("loop2", "loop1");
        Os.symlink("loop1", "loop2");
        tz(directory + "/loop1");
        tz(directory + "/missing");

        Os.setenv("TZ", "XYZ-5:45", true);
        for (String value : new String[] {"Europe/Kiev", " Europe/Madrid ", "GMT+05:30", "GMT+3", "GMT+23:00",
                "Mars/Olympus2", ""}) {
            property(value);
        }
        System.setProperty("user.timezone", "Asia/Tokyo");
        print("user.timezone");

        TimezoneGetter.setInstance(new Getter());
        System.setProperty(PROPERTY, "Europe/Kiev");
        print("getter");
        getterId = "Mars/Olympus3";
        print("getter, unknown");
        getterId = null;
        print("getter, null");
        resetDuringLookup();

        TimeZone zone = TimeZone.getTimeZone("Europe/Madrid");
        TimeZone.setDefault(zone);
        System.clearProperty(PROPERTY);
        System.out.println("kept: " + TimeZone.getDefault().getID());
    }

    static String getterId = "Asia/Kolkata";
    static Runnable duringLookup;

    static class Getter extends TimezoneGetter {
        @Override public String getId() {
            String id = getterId;
            if (duringLookup != null) {
                duringLookup.run();
            }
            return id;
        }
    }

    /** setDefault(null) while a lookup runs, whose zone is then out of date. */
    static void resetDuringLookup() {
        final Runnable reset = new Runnable() {
            @Override public void run() {
                duringLookup = null;
                getterId = "Europe/Madrid";
                TimeZone.setDefault(null);
            }
        };
        TimeZone.setDefault(null);
        getterId = "Asia/Tokyo";
        duringLookup = new Runnable() {
            @Override public void run() {
                Thread thread = new Thread(reset);
                thread.start();
                try {
                    thread.join(10000);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                if (thread.isAlive()) {
                    System.out.println("setDefault waits for the lookup");
                }
            }
        };
        String first = TimeZone.getDefault().getID();
        System.out.println("reset during a lookup: " + first + ", then " + TimeZone.getDefault().getID());

        // android.icu holds the monitor of java.util.TimeZone here, so only this thread can reset
        TimeZone.setDefault(null);
        getterId = "Asia/Tokyo";
        duringLookup = reset;
        first = android.icu.util.TimeZone.getDefault().getID();
        System.out.println("reset during android.icu's: " + first + ", then "
                + android.icu.util.TimeZone.getDefault().getID());

        TimeZone.setDefault(null);
        getterId = "Asia/Kolkata";
        duringLookup = new Runnable() {
            @Override public void run() {
                TimeZone.setDefault(null);
            }
        };
        System.out.println("reset in each lookup: " + TimeZone.getDefault().getID());
        duringLookup = null;
    }

    /** A version 1 TZif file (RFC 8536) with one offset. */
    static byte[] fixedZoneFile(int seconds) {
        byte[] file = new byte[44 + 6 + 4];
        System.arraycopy(new byte[] {'T', 'Z', 'i', 'f'}, 0, file, 0, 4);
        file[39] = 1; // types
        file[43] = 4; // bytes of names
        for (int i = 0; i < 4; i++) {
            file[44 + i] = (byte) (seconds >> (24 - 8 * i));
        }
        System.arraycopy(new byte[] {'O', 'W', 'N', 0}, 0, file, 50, 4);
        return file;
    }
}
