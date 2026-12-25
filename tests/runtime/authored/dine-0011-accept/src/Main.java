// SPDX-License-Identifier: MIT
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

public class Main {
    public static void main(String[] args) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             Socket client = new Socket(server.getInetAddress(), server.getLocalPort());
             Socket accepted = server.accept()) {
            Thread late = new Thread(() -> {
                try {
                    Thread.sleep(200);
                    client.getOutputStream().write(42);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            });
            late.start();
            System.out.println("accepted read " + accepted.getInputStream().read());
            late.join();
        }
        System.out.println("closed");
    }
}
