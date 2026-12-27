// SPDX-License-Identifier: MIT
import java.lang.ref.AppStatic;

/** A shared class with a field of each type. Their values come from the dex file but for that of o. */
class Marked {
    @AppStatic static boolean z = true;
    @AppStatic static byte b = 1;
    @AppStatic static char c = '1';
    @AppStatic static short s = 1;
    @AppStatic static int i = 1;
    @AppStatic static volatile long j = 1;
    @AppStatic static float f = 1;
    @AppStatic static double d = 1;
    @AppStatic static Object o = new String("1");
    @AppStatic private static String kept = "1";
    @AppStatic static final int IN_DEX = 1; // the others get their values in <clinit>
    static int plain = 1;

    static Object get(String field) {
        switch (field) {
            case "z": return z;
            case "b": return b;
            case "c": return c;
            case "s": return s;
            case "i": return i;
            case "j": return j;
            case "f": return f;
            case "d": return d;
            case "o": return o;
            default: return kept;
        }
    }

    static void set(String field, Object value) {
        switch (field) {
            case "z": z = (Boolean) value; break;
            case "b": b = (Byte) value; break;
            case "c": c = (Character) value; break;
            case "s": s = (Short) value; break;
            case "i": i = (Integer) value; break;
            case "j": j = (Long) value; break;
            case "f": f = (Float) value; break;
            case "d": d = (Double) value; break;
            case "o": o = value; break;
            default: kept = (String) value;
        }
    }
}
