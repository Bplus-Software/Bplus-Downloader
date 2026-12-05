package com.bplus.downloader;

import android.webkit.CookieManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** 1.0.24: redirects are followed by hand so session headers never cross hosts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RedirectScopeTest {

    /** One-shot raw HTTP server: reads one request, answers with the given status/headers/body. */
    private static class StubServer {
        final ServerSocket sock;
        final AtomicReference<String> referer = new AtomicReference<>();
        final AtomicReference<String> cookie = new AtomicReference<>();
        final AtomicReference<String> method = new AtomicReference<>();
        volatile int requests = 0;
        private final String location;
        private final Thread thread;

        /** location null -> 200 OK with a small body; otherwise 302 to it. */
        StubServer(String host, String location) throws Exception {
            this.sock = new ServerSocket(0, 8, java.net.InetAddress.getByName(host));
            this.location = location;
            this.thread = new Thread(() -> serveLoop());
            this.thread.setDaemon(true);
            this.thread.start();
        }

        int port() { return sock.getLocalPort(); }

        private void serveLoop() {
            try {
                while (!sock.isClosed()) {
                    Socket s;
                    try { s = sock.accept(); } catch (Exception e) { return; }
                    requests++;
                    try {
                        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
                        String line = r.readLine();
                        if (line != null) method.set(line.split(" ")[0]);
                        while ((line = r.readLine()) != null && !line.isEmpty()) {
                            int i = line.indexOf(':');
                            if (i <= 0) continue;
                            String name = line.substring(0, i).trim();
                            String value = line.substring(i + 1).trim();
                            if (name.equalsIgnoreCase("Referer")) referer.set(value);
                            if (name.equalsIgnoreCase("Cookie")) cookie.set(value);
                        }
                        String body = "ok";
                        StringBuilder resp = new StringBuilder("HTTP/1.1 ");
                        if (location == null) {
                            resp.append("200 OK\r\nContent-Length: ").append(body.length()).append("\r\n\r\n").append(body);
                        } else {
                            resp.append("302 Found\r\nLocation: ").append(location).append("\r\nContent-Length: 0\r\n\r\n");
                        }
                        OutputStream os = s.getOutputStream();
                        os.write(resp.toString().getBytes("ISO-8859-1"));
                        os.flush();
                    } finally {
                        s.close();
                    }
                }
            } catch (Exception ignored) {
            }
        }

        void stop() {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    @Test public void originHostAndRedirectHelpers() {
        assertEquals("https://site.com", DownloadTask.originOf("https://site.com/watch?v=1"));
        assertEquals("http://site.com:8080", DownloadTask.originOf("http://site.com:8080/a/b"));
        assertNull(DownloadTask.originOf("about:blank"));
        assertEquals("site.com", DownloadTask.hostOf("https://Site.COM/x"));
        assertNull(DownloadTask.hostOf("not a url"));
        assertTrue(DownloadTask.isRedirect(301));
        assertTrue(DownloadTask.isRedirect(302));
        assertTrue(DownloadTask.isRedirect(303));
        assertTrue(DownloadTask.isRedirect(307));
        assertTrue(DownloadTask.isRedirect(308));
        assertFalse(DownloadTask.isRedirect(200));
        assertFalse(DownloadTask.isRedirect(404));
    }

    @Test public void redirectToOtherHostDropsSessionHeaders() throws Exception {
        StubServer second = new StubServer("localhost", null);
        StubServer first = new StubServer("127.0.0.1", "http://localhost:" + second.port() + "/final");

        String start = "http://127.0.0.1:" + first.port() + "/file.mp4";
        CookieManager.getInstance().setCookie("http://127.0.0.1:" + first.port() + "/", "sess=abc");
        HttpURLConnection c = DownloadTask.openScoped(start, "GET", "https://page.example/watch?v=7", null, 5000);
        assertEquals(200, c.getResponseCode());
        c.disconnect();
        first.stop();
        second.stop();

        assertEquals("https://page.example/", first.referer.get());
        assertEquals("sess=abc", first.cookie.get());
        assertEquals(1, second.requests);
        assertNull("Referer must not cross to another host", second.referer.get());
        assertNull("Cookie must not cross to another host", second.cookie.get());
    }

    @Test public void sameHostRedirectKeepsReferer() throws Exception {
        RedirectOnceServer rs = new RedirectOnceServer();
        HttpURLConnection c = DownloadTask.openScoped(
                "http://127.0.0.1:" + rs.port() + "/a", "GET", "https://page.example/w", null, 5000);
        assertEquals(200, c.getResponseCode());
        c.disconnect();
        assertEquals("https://page.example/", rs.finalReferer.get());
        rs.stop();
    }

    /** One server: first request to /a gets a same-host redirect to /b, /b is served. */
    private static class RedirectOnceServer {
        final ServerSocket sock;
        final AtomicReference<String> finalReferer = new AtomicReference<>();
        RedirectOnceServer() throws Exception {
            sock = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                try {
                    while (!sock.isClosed()) {
                        Socket s;
                        try { s = sock.accept(); } catch (Exception e) { return; }
                        try {
                            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
                            String req = r.readLine();
                            AtomicReference<String> ref = new AtomicReference<>();
                            String line;
                            while ((line = r.readLine()) != null && !line.isEmpty()) {
                                if (line.toLowerCase().startsWith("referer:")) ref.set(line.substring(8).trim());
                            }
                            String resp;
                            if (req != null && req.contains(" /a ")) {
                                resp = "HTTP/1.1 302 Found\r\nLocation: /b\r\nContent-Length: 0\r\n\r\n";
                            } else {
                                finalReferer.set(ref.get());
                                resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok";
                            }
                            OutputStream os = s.getOutputStream();
                            os.write(resp.getBytes("ISO-8859-1"));
                            os.flush();
                        } finally {
                            s.close();
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();
        }
        int port() { return sock.getLocalPort(); }
        void stop() { try { sock.close(); } catch (Exception ignored) {} }
    }

    @Test public void redirectLoopFailsAfterLimit() throws Exception {
        StubServer s = new StubServer("127.0.0.1", "/loop");
        try {
            DownloadTask.openScoped("http://127.0.0.1:" + s.port() + "/loop", "GET", null, null, 5000);
            fail("expected the redirect limit to stop the loop");
        } catch (Exception expected) {
            // HTTP 302 after MAX_REDIRECTS hops
        } finally {
            s.stop();
        }
        assertTrue("limit caps the hops", s.requests <= 7);
    }
}
