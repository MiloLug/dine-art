// SPDX-License-Identifier: MIT
public class Main {
    public static void main(String[] args) throws Exception {
        for (long size : new long[] {-1, -(1 << 20) - 1, Long.MIN_VALUE, 0, 1}) {
            Thread thread = new Thread(null, () -> System.out.println("runs with " + size), "sized", size);
            thread.start();
            thread.join();
        }
    }
}
