// SPDX-License-Identifier: MIT
import java.io.Serializable;

/** Its serialVersionUID depends on the target: up to 23 the initializer of the superclass counts. */
public class SharedSerial extends SerialBase {
    /** The same for the other order. */
    public static class Second extends SerialBase {}
}

class SerialBase implements Serializable {
    static int i = Integer.parseInt("1");
}
