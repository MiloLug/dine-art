// SPDX-License-Identifier: MIT
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.security.Provider;
import java.security.SecureRandomSpi;
import java.security.Security;
import java.util.Properties;
import java.util.Set;
import java.util.SimpleTimeZone;
import java.util.TimeZone;
import java.util.logging.Handler;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** An app that has installed its own class wherever shared code takes one, and looks from where each is called. */
public class App implements Runnable {
    static boolean armed;

    /** Reports the shared initializer that this is called from. */
    static void called(String what) {
        if (!armed)
            return;
        for (StackTraceElement frame : new Throwable().getStackTrace()) {
            if (frame.getMethodName().equals("<clinit>") && !frame.getClassName().startsWith("App")) {
                System.out.println(what + " in the initializer of " + frame.getClassName());
                return;
            }
        }
    }

    public static class Random extends SecureRandomSpi {
        public Random() {
            called("SecureRandomSpi()");
        }

        @Override protected void engineSetSeed(byte[] seed) {}

        @Override protected void engineNextBytes(byte[] bytes) {
            called("SecureRandomSpi.engineNextBytes");
        }

        @Override protected byte[] engineGenerateSeed(int size) {
            return new byte[size];
        }
    }

    static class AppProvider extends Provider {
        AppProvider() {
            super("AppProvider", 1.0, "");
            put("SecureRandom.APP", "App$Random");
        }

        @Override public synchronized Set<Service> getServices() {
            called("Provider.getServices");
            return super.getServices();
        }

        @Override public synchronized Service getService(String type, String algorithm) {
            called("Provider.getService");
            return super.getService(type, algorithm);
        }
    }

    static class Zone extends SimpleTimeZone {
        Zone() {
            super(3600000, "App/Zone");
        }

        @Override public Object clone() {
            called("TimeZone.clone");
            return super.clone();
        }

        @Override public String getID() {
            called("TimeZone.getID");
            return super.getID();
        }

        @Override public int getOffset(long date) {
            called("TimeZone.getOffset");
            return super.getOffset(date);
        }
    }

    public static class Manager extends LogManager {
        public Manager() {
            called("LogManager()");
        }
    }

    public static class Config {
        public Config() {
            called("java.util.logging.config.class");
        }
    }

    public static class LogHandler extends Handler {
        public LogHandler() {
            called("Handler()");
        }

        @Override public void publish(LogRecord record) {
            called("Handler.publish");
        }

        @Override public void flush() {}

        @Override public void close() {}
    }

    static class AppLogger extends Logger {
        AppLogger(String name) {
            super(name, null);
        }

        @Override public void setParent(Logger parent) {
            called("Logger.setParent");
            super.setParent(parent);
        }
    }

    public static class Sockets extends javax.net.ssl.SSLSocketFactory {
        public Sockets() {
            called("SSLSocketFactory()");
        }

        @Override public String[] getDefaultCipherSuites() {
            return new String[0];
        }

        @Override public String[] getSupportedCipherSuites() {
            return new String[0];
        }

        @Override public Socket createSocket(Socket s, String host, int port, boolean close) {
            return null;
        }

        @Override public Socket createSocket(String host, int port) {
            return null;
        }

        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) {
            return null;
        }

        @Override public Socket createSocket(InetAddress host, int port) {
            return null;
        }

        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
            return null;
        }
    }

    static class Loader extends ClassLoader {
        Loader(ClassLoader parent) {
            super(parent);
        }

        @Override public InputStream getResourceAsStream(String name) {
            called("ClassLoader.getResourceAsStream " + name);
            return super.getResourceAsStream(name);
        }

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            called("ClassLoader.loadClass " + name);
            return super.loadClass(name, resolve);
        }
    }

    /** ThreadLocalRandom's and others' first use asks the thread. */
    static class AppThread extends Thread {
        AppThread(Runnable body) {
            super(body);
        }

        @Override public ClassLoader getContextClassLoader() {
            called("Thread.getContextClassLoader");
            return super.getContextClassLoader();
        }
    }

    private final String[] classes;

    public App(String[] classes) {
        this.classes = classes;
    }

    @Override public void run() {
        try {
            Thread thread = new AppThread(this::initialize);
            thread.start();
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void initialize() {
        try {
            System.setProperty("java.util.logging.manager", "App$Manager");
            System.setProperty("java.util.logging.config.class", "App$Config");
            System.setProperty("java.util.secureRandomSeed", "true");
            System.setProperty("java.protocol.handler.pkgs", "app.none");
            Security.insertProviderAt(new AppProvider(), 1);
            Security.setProperty("ssl.SocketFactory.provider", "App$Sockets");
            URL.setURLStreamHandlerFactory(protocol -> {
                called("URLStreamHandlerFactory");
                return null;
            });
            TimeZone.setDefault(new Zone());
            LogManager.getLogManager().readConfiguration(new ByteArrayInputStream("handlers=App$LogHandler\n".getBytes()));
            for (String name : new String[] {"java.sql", "org.apache.http", "com.android.okhttp"})
                LogManager.getLogManager().addLogger(new AppLogger(name));
            Thread.currentThread().setContextClassLoader(new Loader(App.class.getClassLoader()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        armed = true;
        for (String name : classes) {
            try {
                Class.forName(name, true, App.class.getClassLoader());
            } catch (Throwable e) {
                System.out.println(name + ": " + (e.getCause() != null ? e.getCause() : e));
            }
        }
        armed = false;
    }
}
