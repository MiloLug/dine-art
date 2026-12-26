// SPDX-License-Identifier: MIT
import java.lang.reflect.Field;

public class Main {
    static final int INITIALIZED = 14; // ART's ClassStatus, the top four bits of Class.status

    public static void main(String[] args) throws Exception {
        Field status = Class.class.getDeclaredField("status");
        status.setAccessible(true);
        for (String name : new String[] {"java.lang.Thread", "java.util.logging.LogManager"})
            System.out.println(name + " is initialized: "
                    + (status.getInt(Class.forName(name, false, null)) >>> 28 >= INITIALIZED));
    }
}
