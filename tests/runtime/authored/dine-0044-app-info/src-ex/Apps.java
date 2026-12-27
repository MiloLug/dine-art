// SPDX-License-Identifier: MIT
import dalvik.system.VMRuntime;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Proxy;
import java.net.CookieManager;
import java.net.CookieStore;
import java.net.HttpCookie;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;

public class Apps {
    @Retention(RetentionPolicy.CLASS)
    public @interface BuildTime {}

    static class Base implements Serializable {
        static int i = Integer.parseInt("1");
    }

    static class Serial extends Base {}

    static class SortsItself extends ArrayList<String> {
        boolean sorted;

        SortsItself() {
            super(Arrays.asList("b", "a"));
        }

        @Override public void sort(Comparator<? super String> order) {
            sorted = true;
            super.sort(order);
        }
    }

    /** What depends on the target. */
    public static class Asks implements Probe.App {
        @Override public void run(Probe probe) throws Exception {
            probe.say("target " + VMRuntime.getRuntime().getTargetSdkVersion());
            String text = Object.class.getPackage().toString();
            probe.say(text.equals("package java.lang") ? "up to 24" : text);
            SortsItself list = new SortsItself();
            Collections.sort(list);
            probe.say("List.sort called " + list.sorted);
            Runnable proxy = (Runnable) Proxy.newProxyInstance(Apps.class.getClassLoader(), new Class<?>[] {Runnable.class},
                    (self, method, arguments) -> {
                        probe.say("no arguments: " + Arrays.toString(arguments));
                        return null;
                    });
            proxy.run();
            probe.say("a build-time annotation " + (Class.forName("Noted").getDeclaredAnnotation(BuildTime.class) != null));
            CookieStore cookies = new CookieManager().getCookieStore();
            HttpCookie cookie = new HttpCookie("name", "value");
            cookie.setVersion(0);
            cookie.setDomain("example.com");
            cookies.add(null, cookie);
            probe.say("cookies of a subdomain " + cookies.get(new URI("http://sub.example.com/")).size());
            // up to 23 the superclass' initializer counts
            probe.say("serialVersionUID " + ObjectStreamClass.lookup(Serial.class).getSerialVersionUID());
        }
    }
}
