// SPDX-License-Identifier: MIT
import java.util.Locale;

/** A shared class that an app's thread uses first. Its initializer calls code of that app. */
class Late {
    static final Locale before = Locale.getDefault(), after;
    static final String property = System.getProperty("of");

    static {
        System.setProperty("late", "set");
        Main.ofApp.run();
        after = Locale.getDefault();
    }
}
