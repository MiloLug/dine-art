// SPDX-License-Identifier: MIT
import dalvik.system.DexFile;
import dalvik.system.PathClassLoader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class Main {
    public static void main(String[] args) throws Exception {
        byte[] good;
        try (ZipFile zip = new ZipFile(System.getProperty("java.class.path"));
                InputStream in = zip.getInputStream(zip.getEntry("classes.dex"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; )
                out.write(buffer, 0, n);
            good = out.toByteArray();
        }
        byte[] magic = good.clone(), checksum = good.clone();
        magic[0] = 'x';
        checksum[good.length - 1] ^= 1; // the checksum in the header is another now
        load("bad magic", magic);
        load("cut short", Arrays.copyOf(good, good.length / 2));
        load("fails the verifier", checksum);
        load("good", good);
    }

    static void load(String what, byte[] dex) throws Exception {
        for (int method : new int[] {ZipEntry.STORED, ZipEntry.DEFLATED}) {
            File file = File.createTempFile("broken", ".jar");
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
                ZipEntry entry = new ZipEntry("classes.dex");
                entry.setMethod(method);
                if (method == ZipEntry.STORED) {
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(dex);
                    entry.setSize(dex.length);
                    entry.setCompressedSize(dex.length);
                    entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);
                zip.write(dex);
            }
            System.out.println(what + (method == ZipEntry.STORED ? ", stored" : ", compressed"));
            String path = file.getPath();
            print("  DexFile", () -> new DexFile(path).entries().hasMoreElements() ? "opened" : "EMPTY");
            print("  PathClassLoader", () -> new PathClassLoader(path, null).loadClass("Main") != Main.class ? "loaded" : "OURS");
            file.delete();
        }
    }

    interface Loads {
        String load() throws Exception;
    }

    static void print(String what, Loads loads) throws Exception {
        String result;
        try {
            result = loads.load();
        } catch (IOException | ClassNotFoundException e) {
            result = e.getClass().getSimpleName();
        }
        System.out.println(what + ": " + result);
    }
}
