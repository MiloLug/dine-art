// SPDX-License-Identifier: MIT
import dalvik.system.BaseDexClassLoader;
import dalvik.system.DexFile;
import dalvik.system.PathClassLoader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class Main {
    static volatile Object back;
    static Field list, elements; // BaseDexClassLoader's and DexPathList's

    public static void main(String[] args) throws Exception {
        String own = System.getenv("DEX_LOCATION") + "/dine-0063-dex-file-closed";
        // Uncompressed, so that the mapping has the file's name. Late alone in the second one, which has no class loaded at first.
        File dex = new File(System.getenv("DEX_LOCATION"), "two.jar");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dex))) {
            store(out, "classes.dex", read(own + "-ex.jar", "classes.dex"));
            store(out, "classes2.dex", read(own + ".jar", "classes2.dex"));
        }
        load(dex.getPath());
        if (!isMapped(dex))
            System.out.println("not mapped at first");
        for (int i = 0; i < 100 && back == null; i++)
            collect();
        collect(); // every finalizer ran by now, whichever came first
        System.out.println("a class first loaded after a finalizer brought its loader back: " + ((Supplier<?>) back).get());
        collect();
        System.out.println("still mapped while its class is in use: " + isMapped(dex));
        lastUse(dex);

        useOwn(dex);
        for (int i = 0; i < 100 && back == null; i++)
            collect();
        for (int i = 0; i < 5; i++)
            collect(); // the classes that kept its files open are gone
        Class<?> late = ((DexFile) back).loadClass("Late", empty());
        System.out.println("a class of a DexFile that a finalizer brought back: " + late.getName());
        late = null;
        lastUse(dex);

        useClosed(dex);
        list = BaseDexClassLoader.class.getDeclaredField("pathList");
        list.setAccessible(true);
        elements = list.getType().getDeclaredField("dexElements");
        elements.setAccessible(true);
        closeLoaders(dex);
        for (int i = 0; i < 5; i++)
            collect();

        closeInUse(dex);
        collect();
        System.out.println("mapped after close while its class is in use: " + isMapped(dex));
        lastUse(dex);

        dropInUse(dex);
        for (int i = 0; i < 5; i++)
            collect();
        System.out.println("mapped after its loader dropped it: " + isMapped(dex));
        lastUse(dex);
    }

    static void lastUse(File dex) throws IOException {
        back = null;
        for (int i = 0; i < 100 && isMapped(dex); i++)
            collect();
        System.out.println("mapped after the last use: " + isMapped(dex));
    }

    static ClassLoader empty() {
        return new PathClassLoader("", ClassLoader.getSystemClassLoader().getParent());
    }

    static void useClosed(File file) throws Exception {
        DexFile dex = new DexFile(file);
        dex.close();
        System.out.println("mapped after close: " + isMapped(file));
        useAfterClose(() -> dex.loadClass("Late", empty()));
        useAfterClose(dex::entries);
        dex.close();
    }

    static void useAfterClose(Callable<?> use) throws Exception {
        try {
            System.out.println("still gives " + use.call());
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage());
        }
    }

    static void closeLoaders(File file) throws Exception {
        ClassLoader loader = new PathClassLoader(file.getPath(), ClassLoader.getSystemClassLoader().getParent());
        Field file0 = elements.getType().getComponentType().getDeclaredField("dexFile");
        file0.setAccessible(true);
        ((DexFile) file0.get(Array.get(elements.get(list.get(loader)), 0))).close();
        useAfterClose(() -> loader.loadClass("Late"));
    }

    static void closeInUse(File file) throws Exception {
        DexFile dex = new DexFile(file);
        back = dex.loadClass("Late", empty());
        dex.close();
        useAfterClose(() -> dex.loadClass("Returns", empty()));
    }

    /** As libraries do that patch a running app. */
    static void dropInUse(File file) throws Exception {
        ClassLoader loader = new PathClassLoader(file.getPath(), ClassLoader.getSystemClassLoader().getParent());
        back = loader.loadClass("Late");
        elements.set(list.get(loader), Array.newInstance(elements.getType().getComponentType(), 0));
    }

    /** Its finalizer gives the DexFile back, while a class of it is still there. */
    static class Keeper {
        final DexFile dex;
        final Class<?> used;

        Keeper(DexFile dex) {
            this.dex = dex;
            used = dex.loadClass("Late", empty());
        }

        @Override protected void finalize() {
            back = dex;
        }
    }

    static void useOwn(File dex) throws IOException {
        new Keeper(new DexFile(dex));
    }

    static void load(String dex) throws Exception {
        Consumer<Object> to = object -> back = object;
        new PathClassLoader(dex, ClassLoader.getSystemClassLoader().getParent()).loadClass("Returns").getConstructor(Consumer.class).newInstance(to);
    }

    static byte[] read(String jar, String name) throws IOException {
        try (ZipFile file = new ZipFile(jar); InputStream in = file.getInputStream(file.getEntry(name))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0;)
                out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    /** At a multiple of 4, as ART maps no other; a dex file's size is one too. */
    static void store(ZipOutputStream out, String name, byte[] dex) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        CRC32 crc = new CRC32();
        crc.update(dex);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(dex.length);
        entry.setCrc(crc.getValue());
        byte pad = (byte) ((4 - (30 + name.length()) % 4) % 4);
        byte[] extra = new byte[4 + pad];
        extra[0] = 0x35;
        extra[1] = (byte) 0xd9;
        extra[2] = pad;
        entry.setExtra(extra);
        out.putNextEntry(entry);
        out.write(dex);
    }

    static void collect() {
        Runtime.getRuntime().gc();
        Runtime.getRuntime().runFinalization();
    }

    static boolean isMapped(File file) throws IOException {
        return Files.lines(Paths.get("/proc/self/maps")).anyMatch(line -> line.endsWith(file.getName()));
    }
}
