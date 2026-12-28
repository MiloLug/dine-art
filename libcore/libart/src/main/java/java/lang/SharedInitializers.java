// SPDX-License-Identifier: MIT
package java.lang;

import java.util.Locale;
import java.util.TimeZone;
import java.util.logging.Logger;

/**
 * With several apps in one VM: runs the initializers of shared classes that can call an app's code
 * (its log handler, security provider, class loader) before the first app does. The first app to
 * use such a class would otherwise leave its objects in it, or break it for all with an exception.
 *
 * tests/runtime/authored/dine-0024-shared-initializers finds a class that is missing here.
 *
 * @hide
 */
public final class SharedInitializers {
    private static final String[] CLASSES = {
        "java.security.Security",
        "java.util.logging.LogManager",
        "sun.security.jca.Providers",
        "com.android.org.conscrypt.NativeCrypto",
        "java.util.logging.Logger",
        "android.icu.util.TimeZone",
        "com.android.okhttp.internal.Internal",
        "com.android.okhttp.OkHttpClient",
        "com.android.okhttp.internal.framed.Http2",
        "com.android.okhttp.okio.Okio",
        "com.android.org.bouncycastle.crypto.generators.DHParametersHelper",
        "com.android.org.bouncycastle.jcajce.provider.drbg.EntropyDaemon",
        "com.android.org.conscrypt.CertBlocklistImpl",
        "com.android.org.conscrypt.NativeSslSession",
        "com.android.org.conscrypt.SSLParametersImpl",
        "com.android.org.conscrypt.TrustManagerImpl",
        "sun.net.ftp.impl.FtpClient",
        "java.util.UUID$Holder",
        "java.nio.file.TempFileHelper",
        "java.util.SplittableRandom",
        "java.util.concurrent.ThreadLocalRandom",
        "sun.security.util.AnchorCertificates",
        "java.sql.DriverManager",
        "java.util.prefs.Preferences",
        "java.util.prefs.FileSystemPreferences",
        "java.io.DeleteOnExitHook",
        "org.apache.commons.logging.impl.SimpleLog",
        "org.apache.xml.serializer.Encodings",
        "org.apache.http.impl.cookie.DateUtils",
        "org.apache.http.protocol.RequestDate",
        "org.apache.http.protocol.ResponseDate",
        "sun.util.calendar.JulianCalendar",
        "java.util.JapaneseImperialCalendar",
        "java.time.chrono.JapaneseChronology",
        "android.icu.text.DateFormat$Field",
        "android.icu.util.EasterRule",
        "android.icu.util.SimpleHoliday",
        "android.icu.util.HebrewHoliday",
        "android.icu.impl.data.HolidayBundle_da_DK",
        "android.icu.impl.data.HolidayBundle_de_AT",
        "android.icu.impl.data.HolidayBundle_de_DE",
        "android.icu.impl.data.HolidayBundle_el_GR",
        "android.icu.impl.data.HolidayBundle_en_CA",
        "android.icu.impl.data.HolidayBundle_en_GB",
        "android.icu.impl.data.HolidayBundle_en_US",
        "android.icu.impl.data.HolidayBundle_es_MX",
        "android.icu.impl.data.HolidayBundle_fr_CA",
        "android.icu.impl.data.HolidayBundle_fr_FR",
        "android.icu.impl.data.HolidayBundle_it_IT",
        "android.icu.impl.data.HolidayBundle_ja_JP",
        "org.apache.http.conn.ssl.SSLSocketFactory$NoPreloadHolder",
        "sun.nio.ch.PendingFuture", // keeps an exception, whose stack holds the app that is on it
    };

    private SharedInitializers() {}

    /** On the thread that starts the VM, before any app code runs. */
    static void run() {
        // The VM's defaults, looked up: an app that found none would keep what it looks up as its own.
        Locale.getDefault(Locale.Category.DISPLAY);
        Locale.getDefault(Locale.Category.FORMAT);
        TimeZone.getDefault();
        android.icu.util.TimeZone.getDefault();
        for (String name : CLASSES) {
            try {
                Class.forName(name, true, null);
            } catch (Throwable e) {
                System.logE("The initializer of the shared class " + name + " failed", e);
            }
        }
        // Made at the first record otherwise: the console handler would keep that app's System.err.
        Logger.getLogger("").getHandlers();
    }
}
