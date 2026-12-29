// SPDX-License-Identifier: MIT
import android.icu.util.ULocale;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.CleanupDomain;
import java.lang.ref.PerApp;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.Authenticator;
import java.net.CacheRequest;
import java.net.CacheResponse;
import java.net.ContentHandler;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.DatagramSocket;
import java.net.FileNameMap;
import java.net.HttpURLConnection;
import java.net.JarURLConnection;
import java.net.MalformedURLException;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ResponseCache;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.net.UnknownServiceException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import libcore.icu.ICU;

public class Main extends Embedder {
    static Runnable ofApp; // for Late

    public static void main(String[] args) throws Exception {
        // The VM's, before begin makes the first run; no value of the cases below.
        System.setProperty("of", "the VM");
        Locale.setDefault(Locale.CANADA);
        TimeZone.setDefault(TimeZone.getTimeZone("America/Toronto"));
        begin("appstatics", app -> {});
        String only = System.getProperty("only");
        if (only != null) {
            Main.class.getDeclaredMethod(only).invoke(null);
        } else {
            startValues();
            if (CleanupDomain.ONE_PROCESS)
                fields();
            else
                shared();
            gotEarly();
            modifiers();
            defaults();
            properties();
            temporaryFiles();
            if (CleanupDomain.ONE_PROCESS)
                streams();
            network();
            initializer();
            if (CleanupDomain.ONE_PROCESS) {
                unwinding();
                letGo();
            }
        }
        end();
    }

    static native Object jniGet(Class<?> holder, String field, String signature);
    static native void jniSetInt(Class<?> holder, String field, int value);
    static native void jniSetLong(Class<?> holder, String field, long value);
    static native void jniSetObject(Class<?> holder, String field, String signature, Object value);

    interface Get<T> {
        T get() throws Exception;
    }

    /** What get returns on a thread of run, or of no app for null. */
    static <T> T on(Run run, Get<T> get) throws Exception {
        Object[] got = {"NOTHING"};
        Thread thread = new Thread(run == null ? OUTSIDE : run.group, () -> {
            try {
                got[0] = get.get();
            } catch (Throwable e) {
                got[0] = null;
                System.out.println("THREW " + e);
                e.printStackTrace(System.out);
            }
        });
        thread.setDaemon(true);
        thread.start();
        thread.join(60_000);
        if (thread.isAlive())
            System.out.println("DOESN'T END: " + thread.getStackTrace()[0]);
        @SuppressWarnings("unchecked") T value = (T) got[0];
        return value;
    }

    static void call(Run run, Body body) throws Exception {
        on(run, () -> {
            body.run();
            return null;
        });
    }

    static Field field(Class<?> holder, String name) throws Exception {
        Field field = holder.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The ways to a static field. */
    enum Way {
        BYTECODE {
            @Override Object get(Field field) {
                return Marked.get(field.getName());
            }

            @Override void set(Field field, Object value) {
                Marked.set(field.getName(), value);
            }
        },
        REFLECTION {
            @Override Object get(Field field) throws Exception {
                return field.get(null);
            }

            @Override void set(Field field, Object value) throws Exception {
                field.set(null, value);
            }
        },
        TYPED_REFLECTION {
            @Override Object get(Field field) throws Exception {
                switch (field.getName()) {
                    case "z": return field.getBoolean(null);
                    case "b": return field.getByte(null);
                    case "c": return field.getChar(null);
                    case "s": return field.getShort(null);
                    case "i": return field.getInt(null);
                    case "j": return field.getLong(null);
                    case "f": return field.getFloat(null);
                    case "d": return field.getDouble(null);
                    default: return field.get(null);
                }
            }

            @Override void set(Field field, Object value) throws Exception {
                switch (field.getName()) {
                    case "z": field.setBoolean(null, (Boolean) value); break;
                    case "b": field.setByte(null, (Byte) value); break;
                    case "c": field.setChar(null, (Character) value); break;
                    case "s": field.setShort(null, (Short) value); break;
                    case "i": field.setInt(null, (Integer) value); break;
                    case "j": field.setLong(null, (Long) value); break;
                    case "f": field.setFloat(null, (Float) value); break;
                    case "d": field.setDouble(null, (Double) value); break;
                    default: field.set(null, value);
                }
            }
        },
        HANDLE {
            @Override Object get(Field field) throws Exception {
                return invoke(MethodHandles.lookup().unreflectGetter(field), null);
            }

            @Override void set(Field field, Object value) throws Exception {
                invoke(MethodHandles.lookup().unreflectSetter(field), value);
            }
        },
        JNI {
            @Override Object get(Field field) {
                return jniGet(Marked.class, field.getName(), signature(field));
            }

            @Override void set(Field field, Object value) throws Exception {
                if (field.getType() == int.class)
                    jniSetInt(Marked.class, field.getName(), (Integer) value);
                else if (field.getType() == long.class)
                    jniSetLong(Marked.class, field.getName(), (Long) value);
                else if (!field.getType().isPrimitive())
                    jniSetObject(Marked.class, field.getName(), signature(field), value);
                else
                    field.set(null, value);
            }
        };

        abstract Object get(Field field) throws Exception;
        abstract void set(Field field, Object value) throws Exception;

        static String signature(Field field) {
            Class<?> type = field.getType();
            return type.isPrimitive() ? field.getName().toUpperCase(Locale.ROOT)
                    : "L" + type.getName().replace('.', '/') + ";";
        }

        // a setter with a value, else a getter
        static Object invoke(MethodHandle handle, Object value) throws Exception {
            try {
                if (handle.type().parameterCount() == 0)
                    return (Object) handle.invoke();
                handle.invoke(value);
                return null;
            } catch (Exception | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new Error(e);
            }
        }
    }

    /** The value for n of each of Marked's fields. */
    static Map<Field, Object> values(int n) throws Exception {
        Map<Field, Object> values = new LinkedHashMap<>();
        values.put(field(Marked.class, "z"), n % 2 == 1);
        values.put(field(Marked.class, "b"), (byte) n);
        values.put(field(Marked.class, "c"), (char) ('0' + n));
        values.put(field(Marked.class, "s"), (short) n);
        values.put(field(Marked.class, "i"), n);
        values.put(field(Marked.class, "j"), (long) n);
        values.put(field(Marked.class, "f"), (float) n);
        values.put(field(Marked.class, "d"), (double) n);
        values.put(field(Marked.class, "o"), "" + n);
        values.put(field(Marked.class, "kept"), "" + n);
        return values;
    }

    static void set(Run run, Way way, int n) throws Exception {
        call(run, () -> {
            for (Map.Entry<Field, Object> value : values(n).entrySet())
                way.set(value.getKey(), value.getValue());
        });
    }

    /** Whether run finds the values for n, whichever way it reads them. */
    static boolean finds(String what, Run run, int n) throws Exception {
        return on(run, () -> {
            boolean all = true;
            for (Way way : Way.values()) {
                for (Map.Entry<Field, Object> value : values(n).entrySet()) {
                    Object got = way.get(value.getKey());
                    if (!Objects.equals(got, value.getValue())) {
                        System.out.println(what + ": " + value.getKey().getName() + " by " + way + " is " + got
                                + ", NOT " + value.getValue());
                        all = false;
                    }
                }
            }
            return all;
        });
    }

    /** An app's thread is the first to use the class: the values it starts with are the VM's all the same. */
    static void startValues() throws Exception {
        Run a = new Run("a"), b = new Run("b");
        boolean first = finds("the first run", a, 1), other = finds("the other run", b, 1);
        System.out.println("start values: " + first + " " + other + " " + finds("the VM", null, 1));
        Get<Object> inDex = () -> field(Marked.class, "IN_DEX").get(null);
        System.out.println(" from the dex file: " + on(a, inDex) + " " + on(b, inDex) + " " + on(null, inDex));
    }

    static void fields() throws Exception {
        for (Way way : Way.values()) {
            Run a = new Run("a"), b = new Run("b"), none = new Run("none");
            set(a, way, 2);
            set(b, way, 3);
            boolean own = finds("a", a, 2) & finds("b", b, 3), outside = finds("no app", null, 1);
            boolean keeps = finds("none", none, 1);
            for (int n = 4; n < 6; n++) {
                set(null, way, n);
                outside &= finds("no app", null, n);
                keeps &= finds("none", none, 1);
            }
            own &= finds("a", a, 2) & finds("b", b, 3);
            boolean anew = finds("a's next run", new Run("a"), 1);
            set(null, way, 1);
            System.out.println("set by " + way + ": each run its own " + own + ", threads of no app theirs " + outside
                    + ", a run without its own keeps the VM's " + keeps + " and so does a's next " + anew);

            Field o = field(Marked.class, "o");
            call(a, () -> way.set(o, null));
            System.out.println(" null: " + on(a, () -> way.get(o)) + ", b " + on(b, () -> way.get(o)) + ", no app "
                    + on(null, () -> way.get(o)));
        }
        Run a = new Run("a");
        call(a, () -> Marked.plain = 2);
        System.out.println("a field without the annotation: " + on(null, () -> Marked.plain));
    }

    /** Without the option a group with a CleanupDomain has the field that all have. */
    static void shared() throws Exception {
        for (Way way : Way.values()) {
            Run a = new Run("a"), b = new Run("b");
            set(a, way, 2);
            boolean all = finds("a", a, 2) & finds("b", b, 2) & finds("the VM", null, 2);
            set(null, way, 1);
            System.out.println("set by " + way + ": one value for all " + (all & finds("a", a, 1)));
        }
    }

    /** A Field keeps a copy of the flags, which a class gets when it is initialized. */
    static void gotEarly() throws Exception {
        Class<?> early = Class.forName("Early", false, Main.class.getClassLoader());
        Field z = field(early, "z"), o = field(early, "o");
        Run a = new Run("a");
        call(a, () -> {
            z.setBoolean(null, true);
            o.set(null, "a's");
        });
        System.out.println("a Field from before the initializer: a " + on(a, () -> z.getBoolean(null)) + " "
                + on(a, () -> o.get(null)) + ", bytecode " + on(a, () -> Early.z + " " + Early.o)
                + "; the VM " + on(null, () -> z.getBoolean(null)) + " " + on(null, () -> o.get(null)));
        System.out.println(" its modifiers: " + Modifier.toString(z.getModifiers()));
    }

    static void modifiers() throws Exception {
        System.out.println("modifiers: " + Modifier.toString(field(Marked.class, "i").getModifiers()) + "; "
                + Modifier.toString(field(Marked.class, "j").getModifiers()) + "; "
                + Modifier.toString(field(TimeZone.class, "defaultTimeZone").getModifiers()));
    }

    /** One of Java's defaults: its getter and what sets it to a text. */
    static class Default {
        final String name;
        final Get<Object> get;
        final Setter set;
        final String[] values;

        interface Setter {
            void set(String value) throws Exception;
        }

        /** values: two of no app, a's, b's. */
        Default(String name, Get<Object> get, Setter set, String... values) {
            this.name = name;
            this.get = get;
            this.set = set;
            this.values = values;
        }

        String of(Run run) throws Exception {
            return on(run, () -> String.valueOf(get.get()));
        }

        void check() throws Exception {
            Run none = new Run("none"), a = new Run("a"), b = new Run("b");
            String before = of(null), vm = of(none), without = "";
            for (int i : new int[] {0, 1}) {
                call(null, () -> set.set(values[i]));
                without += " " + orTheVms(of(none), vm);
            }
            call(a, () -> set.set(values[2]));
            call(b, () -> set.set(values[3]));
            System.out.println(name + ": no app " + of(null) + ", a " + of(a) + ", b " + of(b) + ", without its own"
                    + without + ", a's next " + orTheVms(of(new Run("a")), vm));
            call(null, () -> set.set(before));
            if (!of(null).equals(before))
                System.out.println(name + ": NO APP HAS " + of(null) + ", NOT " + before);
        }

        static String orTheVms(String value, String vm) {
            return value.equals(vm) ? "the VM's" : value;
        }
    }

    static void defaults() throws Exception {
        String[] locales = {"fr-FR", "it-IT", "de-DE", "ja-JP"}, zones = {"Europe/Paris", "Europe/Rome", "Europe/Berlin", "Asia/Tokyo"};
        Default.Setter locale = tag -> Locale.setDefault(Locale.forLanguageTag(tag));
        Default.Setter zone = id -> TimeZone.setDefault(TimeZone.getTimeZone(id));
        new Default("Locale", () -> Locale.getDefault().toLanguageTag(), locale, locales).check();
        String icu = ICU.getDefaultLocale();
        call(new Run("a"), () -> Locale.setDefault(Locale.forLanguageTag("de-DE")));
        boolean stays = ICU.getDefaultLocale().equals(icu);
        Locale before = on(null, Locale::getDefault);
        call(null, () -> Locale.setDefault(Locale.FRANCE));
        stays &= ICU.getDefaultLocale().equals(icu);
        call(null, () -> Locale.setDefault(before));
        System.out.println(" ICU's native default, one for all, stays the VM's: " + stays);
        for (Locale.Category category : Locale.Category.values())
            new Default("Locale " + category, () -> Locale.getDefault(category).toLanguageTag(),
                    tag -> Locale.setDefault(category, Locale.forLanguageTag(tag)), locales).check();
        new Default("ULocale", () -> ULocale.getDefault().toLanguageTag(), locale, locales).check();
        for (ULocale.Category category : ULocale.Category.values())
            new Default("ULocale " + category, () -> ULocale.getDefault(category).toLanguageTag(), locale, locales).check();
        ULocale of = new ULocale("de_DE@foo=bar"), same = new ULocale("de_DE"); // the same Locale
        Run a = new Run("a"), b = new Run("b");
        call(a, () -> ULocale.setDefault(of));
        call(b, () -> ULocale.setDefault(same));
        System.out.println(" " + of.toLocale().equals(same.toLocale()) + ", a " + on(a, ULocale::getDefault) + ", b " + on(b, ULocale::getDefault));
        new Default("TimeZone", () -> TimeZone.getDefault().getID(), zone, zones).check();
        new Default("ICU's TimeZone", () -> android.icu.util.TimeZone.getDefault().getID(), zone, zones).check();
    }

    /** A run starts with a copy of the VM's table. */
    static void properties() throws Exception {
        System.setProperty("of", "no app");
        Run a = new Run("a"), b = new Run("b");
        Get<Object> of = () -> System.getProperty("of");
        call(a, () -> System.setProperty("of", "a"));
        call(b, () -> System.clearProperty("of"));
        Run[] made = new Run[1];
        call(a, () -> made[0] = new Run("made by a"));
        System.out.println("properties: no app " + on(null, of) + ", a " + on(a, of) + ", b " + on(b, of)
                + ", one that a made " + on(made[0], of));
        Properties before = on(b, System::getProperties);
        call(b, () -> {
            Properties own = new Properties();
            own.setProperty("own", "b");
            own.setProperty("os.name", "b");
            System.setProperties(own);
        });
        Get<Object> own = () -> System.getProperty("own") + " " + "b".equals(System.getProperty("os.name"));
        System.out.println(" setProperties: b " + on(b, own) + ", a " + on(a, own) + ", no app " + on(null, own));
        call(b, () -> System.setProperties(before));
    }

    static void temporaryFiles() throws Exception {
        Get<Path> made = () -> {
            Path file = Files.createTempFile("app", null);
            Files.delete(file);
            return file.getParent();
        };
        Path vm = on(null, made);
        String right = "";
        for (String name : new String[] {"a", "b"}) {
            Path dir = File.createTempFile("app", null).toPath();
            Files.delete(dir);
            Files.createDirectory(dir);
            Run run = new Run(name);
            Path in = on(run, () -> {
                String before = System.setProperty("java.io.tmpdir", dir.toString());
                Path got = made.get();
                System.setProperty("java.io.tmpdir", before);
                return got;
            });
            right += name + " " + in.equals(CleanupDomain.ONE_PROCESS ? dir : vm) + ", ";
            Files.delete(dir);
        }
        System.out.println(" temporary files where they belong: " + right + "the VM's " + on(null, made).equals(vm));
    }

    /** Each run has its own three on the process's descriptors. */
    static void streams() throws Exception {
        Run a = new Run("a"), b = new Run("b");
        PrintStream vm = System.out;
        boolean own = on(a, () -> System.out) != vm && on(a, () -> System.out) != on(b, () -> System.out)
                && on(a, () -> System.err) != on(b, () -> System.err) && on(a, () -> System.in) != on(b, () -> System.in)
                && on(null, () -> System.out) == vm;
        System.out.println("streams: each run its own " + own);

        call(a, () -> {
            PrintStream before = System.out;
            PrintStream wraps = new PrintStream(before, true) {
                @Override public void println(String line) {
                    super.println(" a's stream: " + line);
                }
            };
            System.setOut(wraps);
            System.out.println("the same as it set: " + (System.out == wraps));
            System.setErr(wraps);
            System.setIn(new ByteArrayInputStream(new byte[] {7}));
        });
        call(b, () -> System.out.println(" b's stream"));
        System.out.println(" System.in: a reads " + on(a, () -> System.in.read()) + ", err is a's: "
                + on(a, () -> System.err == System.out) + ", b's " + on(b, () -> System.err == System.out));
        call(a, () -> System.out.close());
        call(a, () -> System.out.println("NOT CLOSED"));
        call(b, () -> System.out.println(" b's is open"));
        System.out.println(" and so is the VM's");

        Run c = new Run("c");
        CountDownLatch locked = new CountDownLatch(1), printed = new CountDownLatch(1);
        c.thread(() -> {
            synchronized (System.out) {
                locked.countDown();
                printed.await(20, TimeUnit.SECONDS);
            }
        });
        locked.await();
        call(b, () -> {
            System.out.println(" b prints while c holds its stream's lock");
            printed.countDown();
        });
    }

    /** How get and set of one of java.net's defaults work out; set may be a "once" that throws. */
    static class NetDefault {
        final String name;
        final Get<Object> get;
        final Default.Setter set;

        NetDefault(String name, Get<Object> get, Default.Setter set) {
            this.name = name;
            this.get = get;
            this.set = set;
        }

        String set(Run run, String value) throws Exception {
            return on(run, () -> {
                try {
                    set.set(value);
                    return "set";
                } catch (Error | IOException e) {
                    return "already set";
                }
            });
        }

        void check() throws Exception {
            Run a = new Run("a"), b = new Run("b");
            String vm = String.valueOf(on(null, get));
            String sets = set(a, "a") + ", " + set(b, "b") + ", again " + set(a, "a");
            System.out.println(" " + name + " (" + sets + "): a " + on(a, get) + ", b " + on(b, get) + ", none "
                    + on(new Run("none"), get) + ", the VM as before " + String.valueOf(on(null, get)).equals(vm));
        }
    }

    static class Cookies extends CookieManager {
        final String of;

        Cookies(String of) {
            this.of = of;
        }

        @Override public String toString() {
            return "of " + of;
        }
    }

    static class Proxies extends ProxySelector {
        final String of;

        Proxies(String of) {
            this.of = of;
        }

        @Override public List<Proxy> select(URI uri) {
            return Collections.singletonList(Proxy.NO_PROXY);
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException e) {}

        @Override public String toString() {
            return "of " + of;
        }
    }

    static class Responses extends ResponseCache {
        final String of;

        Responses(String of) {
            this.of = of;
        }

        @Override public CacheResponse get(URI uri, String method, Map<String, List<String>> headers) {
            return null;
        }

        @Override public CacheRequest put(URI uri, URLConnection connection) {
            return null;
        }

        @Override public String toString() {
            return "of " + of;
        }
    }

    static class Connection extends URLConnection {
        final String of;

        Connection(URL url, String of) {
            super(url);
            this.of = of;
        }

        @Override public void connect() {}

        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override public String getContentType() {
            return "test/test";
        }

        @Override public String toString() {
            return "of " + of;
        }
    }

    static String name(Object of) {
        return of == null ? "null" : of.toString().startsWith("of ") ? of.toString() : "the default";
    }

    /** What makes a socket throws who made it. */
    static String thrown(Body makes) throws Exception {
        try {
            makes.run();
            return "the default";
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    static void network() throws Exception {
        System.out.println("java.net");
        new NetDefault("cookies", () -> name(CookieHandler.getDefault()), of -> CookieHandler.setDefault(new Cookies(of))).check();
        new NetDefault("proxies", () -> name(ProxySelector.getDefault()), of -> ProxySelector.setDefault(new Proxies(of))).check();
        new NetDefault("responses", () -> name(ResponseCache.getDefault()), of -> ResponseCache.setDefault(new Responses(of))).check();
        new NetDefault("passwords", () -> {
            PasswordAuthentication login = Authenticator.requestPasswordAuthentication(null, 1, "", "", "");
            return login == null ? "null" : login.getUserName();
        }, of -> Authenticator.setDefault(new Authenticator() {
            @Override protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication("of " + of, new char[0]);
            }
        })).check();
        new NetDefault("file names", () -> {
            FileNameMap map = URLConnection.getFileNameMap();
            return map.getContentTypeFor("x.html") + " " + (map == URLConnection.getFileNameMap());
        }, of -> URLConnection.setFileNameMap(file -> "of " + of)).check();
        Connection any = new Connection(null, "nobody");
        new NetDefault("caches", () -> any.getDefaultUseCaches(), of -> any.setDefaultUseCaches(of.equals("b"))).check();
        new NetDefault("interaction", () -> URLConnection.getDefaultAllowUserInteraction(),
                of -> URLConnection.setDefaultAllowUserInteraction(of.equals("a"))).check();
        new NetDefault("redirects", () -> HttpURLConnection.getFollowRedirects(),
                of -> HttpURLConnection.setFollowRedirects(of.equals("b"))).check();
        new NetDefault("handlers", () -> {
            try {
                return new URL("test:x").openConnection().toString();
            } catch (MalformedURLException e) {
                return "unknown";
            }
        }, of -> URL.setURLStreamHandlerFactory(protocol -> !protocol.equals("test") ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                return new Connection(url, of);
            }
        })).check();
        new NetDefault("contents", () -> {
            try {
                return name(new Connection(new URL("file:x"), "").getContent());
            } catch (UnknownServiceException e) {
                return "unknown";
            }
        }, of -> URLConnection.setContentHandlerFactory(type -> new ContentHandler() {
            @Override public Object getContent(URLConnection connection) {
                return "of " + of;
            }
        })).check();
        new NetDefault("sockets", () -> thrown(() -> new Socket().close()), of -> Socket.setSocketImplFactory(() -> {
            throw new IllegalStateException("of " + of);
        })).check();
        new NetDefault("server sockets", () -> thrown(() -> new ServerSocket().close()), of -> ServerSocket.setSocketFactory(() -> {
            throw new IllegalStateException("of " + of);
        })).check();
        new NetDefault("datagram sockets", () -> thrown(() -> new DatagramSocket().close()),
                of -> DatagramSocket.setDatagramSocketImplFactory(() -> {
                    throw new IllegalStateException("of " + of);
                })).check();

        any.setDefaultUseCaches(true);
        Run a = new Run("a"), b = new Run("b");
        Get<Object> jar = () -> ((JarURLConnection) new URL("jar:file:" + CODE + "!/").openConnection()).getJarFile();
        Object ofA = on(a, jar), ofB = on(b, jar), ofVm = on(null, jar);
        System.out.println(" cached jar files: a's its own " + (ofA != ofB && ofA != ofVm) + ", kept " + (ofA == on(a, jar))
                + ", the VM's " + (ofB != ofVm) + " " + (ofVm == on(null, jar)));
    }

    /** The initializer of a shared class works for all apps; the app's code that it calls doesn't. */
    static void initializer() throws Exception {
        System.setProperty("of", "no app");
        Run a = new Run("a");
        call(a, () -> {
            Locale.setDefault(Locale.JAPAN);
            System.setProperty("of", "a");
            ofApp = (Runnable) a.loader.loadClass("Apps$InInitializer").newInstance();
        });
        System.out.println("a shared class's initializer on a's thread");
        String vm = on(null, () -> Locale.getDefault().toString());
        call(a, () -> System.out.println(" finds the VM's: " + Late.before.toString().equals(vm) + " "
                + Late.after.toString().equals(vm) + " " + Late.property));
        ofApp = null;
        System.out.println(" after it: a " + on(a, Locale::getDefault) + ", the VM the same as before: "
                + on(null, () -> Locale.getDefault().toString()).equals(vm));
        System.out.println(" what it sets is the VM's: " + on(new Run("next"), () -> System.getProperty("late")) + ", a's "
                + on(a, () -> System.getProperty("late")));
    }

    static void unwinds(Probe.App app, Probe probe) throws Exception {
        try {
            app.run(probe);
        } finally {
            probe.say(System.getProperty("of"));
            System.setProperty("of", "an ended run");
        }
    }

    static void unwinding() throws Exception {
        System.setProperty("of", "no app");
        Run a = new Run("a");
        call(a, () -> System.setProperty("of", "a"));
        java.lang.reflect.Constructor<?> made = a.loader.loadClass("Apps$Loops").getDeclaredConstructor();
        made.setAccessible(true);
        Probe.App app = (Probe.App) made.newInstance();
        a.thread(() -> unwinds(app, a.probe)).ready(1).stop().ends(30);
        System.out.println("shared code after the end of its run: " + a.probe.said() + "; no app "
                + on(null, () -> System.getProperty("of")));
    }

    private static final PerApp<Object[]> TABLE = new PerApp<Object[]>() {
        @Override protected Object[] make() {
            return new Object[1];
        }

        @Override protected void close(Object[] table) {}
    };

    /** Nothing keeps an ended run's values. */
    static void letGo() throws Exception {
        Map<String, WeakReference<?>> left = ended();
        await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            left.values().removeIf(value -> value.get() == null);
            return left.isEmpty();
        });
        System.out.println("an ended run is let go: " + (left.isEmpty() ? "all" : "BUT FOR " + left.keySet()));
    }

    static Map<String, WeakReference<?>> ended() throws Exception {
        Run a = new Run("a");
        Map<String, WeakReference<?>> refs = new LinkedHashMap<>();
        call(a, () -> {
            Object selector = a.loader.loadClass("Apps$Proxies").newInstance();
            ProxySelector.setDefault((ProxySelector) selector);
            refs.put("the proxies", new WeakReference<>(selector));
            Object factory = a.loader.loadClass("Apps$Handlers").newInstance();
            URL.setURLStreamHandlerFactory((URLStreamHandlerFactory) factory);
            refs.put("the handlers", new WeakReference<>(factory));
            URL url = new URL("jar:file:" + CODE + "!/");
            Object jar = ((JarURLConnection) url.openConnection()).getJarFile();
            refs.put("a jar file", new WeakReference<>(jar));
            for (String name : new String[] {"a field", "a table", "a property"}) {
                Object value = a.loader.loadClass("Apps$Value").newInstance();
                refs.put(name, new WeakReference<>(value));
                if (name.equals("a field"))
                    Marked.o = value;
                else if (name.equals("a table"))
                    TABLE.get()[0] = value;
                else
                    System.getProperties().put("value", value);
            }
            refs.put("the loader", new WeakReference<>(a.loader));
            refs.put("the domain", new WeakReference<>(a.domain));
        });
        a.finish();
        return refs;
    }
}
