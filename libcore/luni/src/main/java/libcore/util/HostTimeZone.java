// SPDX-License-Identifier: MIT
package libcore.util;

import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;
import libcore.io.IoUtils;
import libcore.io.Libcore;
import org.apache.harmony.luni.internal.util.TimezoneGetter;

/**
 * Finds the time zone that the host is set to.
 *
 * @hide
 */
public final class HostTimeZone {
    private static final String ZONEINFO = "/zoneinfo/";
    private static final int MAX_LINKS = 40;
    private static final int MAX_LINE = 1024;
    /** The largest offset that java.time.ZoneOffset takes. */
    private static final int MAX_OFFSET_MINUTES = 18 * 60;

    private static final Set<String> reportedIds = new HashSet<>();

    private HostTimeZone() {}

    /**
     * The first source that names a zone decides. One that names a zone ICU doesn't know gives a zone
     * of the host's present offset: a later source could name another zone than the one that was set.
     */
    public static TimeZone find() {
        TimezoneGetter getter = TimezoneGetter.getInstance();
        String id = getter != null ? trimToNull(getter.getId()) : null;
        if (id == null) {
            id = trimToNull(System.getProperty("persist.sys.timezone"));
        }
        if (id != null) {
            TimeZone zone = TimeZone.getTimeZone(id);
            boolean known = id.equals("GMT") || !zone.getID().equals("GMT");
            return known && Math.abs(zone.getRawOffset()) <= MAX_OFFSET_MINUTES * 60000
                    ? zone : ofHostOffset(id);
        }

        id = fromEnvironment(getTz());
        if (id == null) {
            id = fromLinks("/etc/localtime");
        }
        if (id == null) {
            id = trimToNull(readFirstLine("/etc/timezone"));
        }
        // No custom ids here: GMT+5 in TZ is a POSIX rule, 5 hours west of Greenwich.
        return id != null && ZoneInfo.forId(id) != null ? TimeZone.getTimeZone(id) : ofHostOffset(id);
    }

    private static String trimToNull(String s) {
        s = s != null ? s.trim() : "";
        return s.isEmpty() ? null : s;
    }

    private static String fromEnvironment(byte[] value) {
        if (value == null) {
            return null;
        }
        String tz = toAscii(value);
        if (!isAscii(value)) {
            return tz;
        }
        if (tz.startsWith(":")) {
            tz = tz.substring(1);
        }
        if (tz.isEmpty()) {
            return "UTC";
        }
        if (!tz.startsWith("/")) {
            return withoutVariant(tz);
        }
        String id = inZoneinfo(tz);
        if (id == null) {
            id = fromLinks(tz);
        }
        return id != null ? id : tz;
    }

    /**
     * The id in the first path with a zoneinfo directory that the links from path lead to, or null.
     * Not in the last one: there an alias may have become its target. A target that isn't ASCII ends
     * the search as an unknown id.
     */
    private static String fromLinks(String path) {
        for (int i = 0; i < MAX_LINKS; i++) {
            byte[] value = readLink(path);
            if (value == null) {
                return null;
            }
            String target = toAscii(value);
            if (!isAscii(value)) {
                return target;
            }
            path = target.startsWith("/") ? target : new File(path).getParent() + "/" + target;
            String id = inZoneinfo(path);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    private static String inZoneinfo(String path) {
        path = new File(path).getPath(); // drops repeated slashes
        int directory = path.lastIndexOf(ZONEINFO);
        return directory < 0 ? null
                : withoutVariant(path.substring(directory + ZONEINFO.length()));
    }

    private static String withoutVariant(String id) {
        return id.startsWith("posix/") || id.startsWith("right/") ? id.substring(6) : id;
    }

    private static boolean isAscii(byte[] bytes) {
        for (byte b : bytes) {
            if (b < 0) {
                return false;
            }
        }
        return true;
    }

    /** ASCII text as it is, any other byte as \xff, which no id contains. */
    private static String toAscii(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            if (b >= 0) {
                text.append((char) b);
            } else {
                text.append("\\x").append(Integer.toHexString(b & 0xff));
            }
        }
        return text.toString();
    }

    /** Null for a file that can't be read or isn't ASCII text. */
    private static String readFirstLine(String path) {
        byte[] bytes = new byte[MAX_LINE];
        int count;
        FileDescriptor fd = null;
        try {
            // Not Libcore.os: an app's StrictMode policy may throw there.
            fd = Libcore.rawOs.open(path, OsConstants.O_RDONLY, 0);
            count = Libcore.rawOs.read(fd, bytes, 0, bytes.length);
        } catch (ErrnoException | InterruptedIOException e) {
            return null;
        } finally {
            IoUtils.closeQuietly(fd);
        }
        int end = 0;
        while (end < count && bytes[end] != '\n') {
            byte b = bytes[end++];
            if ((b < ' ' && b != '\t' && b != '\r') || b == 0x7f) {
                return null;
            }
        }
        return new String(bytes, 0, end, StandardCharsets.US_ASCII);
    }

    private static TimeZone ofHostOffset(String id) {
        int minutes = getLocalOffsetSeconds() / 60;
        TimeZone zone = TimeZone.getTimeZone(minutes == 0 || Math.abs(minutes) > MAX_OFFSET_MINUTES
                ? "GMT" : TimeZone.createGmtOffsetString(true, true, minutes * 60000));
        boolean first;
        synchronized (reportedIds) {
            first = reportedIds.add(id);
        }
        if (first) {
            System.logW((id != null ? "Unknown host time zone \"" + id + "\"" : "The host names no time zone")
                    + ", using its present offset: " + zone.getID());
        }
        return zone;
    }

    // Bytes, since JNI's strings abort a VM with -Xcheck:jni on text that isn't UTF-8.

    /** TZ, or null when it isn't set. */
    private static native byte[] getTz();

    /** The target of a link, or null for any other path. */
    private static native byte[] readLink(String path);

    /** The offset from UTC that localtime_r gives for now. */
    private static native int getLocalOffsetSeconds();
}
