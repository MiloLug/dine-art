// SPDX-License-Identifier: MIT
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;

/** Answers each request with "ok" and keeps the connection. */
public class Server {
    final AtomicInteger connections = new AtomicInteger();
    final URL url;

    Server() throws IOException {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        url = new URL("http://127.0.0.1:" + server.getLocalPort() + "/");
        daemon(() -> {
            while (true) {
                Socket client = server.accept();
                connections.incrementAndGet();
                daemon(() -> serve(client));
            }
        });
    }

    private static void serve(Socket client) throws IOException {
        InputStream in = client.getInputStream();
        for (int c, ends = 0; (c = in.read()) != -1; ) {
            if (c == '\n' && ++ends == 2) {
                client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes());
                ends = 0;
            } else if (c != '\r' && c != '\n') {
                ends = 0;
            }
        }
        client.close();
    }

    private static void daemon(Embedder.Body body) {
        Thread thread = new Thread(() -> {
            try {
                body.run();
            } catch (Exception e) {
                // the client has gone
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    /** Reads the whole answer, so the connection goes back to its pool. */
    public static void read(HttpURLConnection connection) throws IOException {
        try (InputStream in = connection.getInputStream()) {
            while (in.read() != -1) {
            }
        }
    }

    void get() throws IOException {
        read((HttpURLConnection) url.openConnection());
    }
}
