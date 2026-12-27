// SPDX-License-Identifier: MIT
import java.util.ArrayList;
import java.util.List;

/** What the failure hook got. */
public class Failures {
    static class Failure {
        final String kind, thread, summary, details;
        final long tag;

        Failure(String[] parts, int at) {
            kind = parts[at];
            tag = Long.parseLong(parts[at + 1]);
            thread = parts[at + 2];
            summary = parts[at + 3];
            details = parts[at + 4];
        }
    }

    /** The calls since the last take. */
    static List<Failure> take() {
        String[] parts = takeParts();
        List<Failure> failures = new ArrayList<>();
        for (int at = 0; at < parts.length; at += 5)
            failures.add(new Failure(parts, at));
        return failures;
    }

    static native boolean hook();
    static native void hold(boolean hold); // from here on a call doesn't return until hold(false)
    static native int inHook();
    static native void setCheckJni(boolean enabled);
    static native void logErrors(); // from here on the log's errors are kept for takeErrors
    static native String[] takeErrors(); // the lines since the last take
    private static native String[] takeParts();
}
