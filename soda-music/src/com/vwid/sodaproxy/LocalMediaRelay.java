package com.vwid.sodaproxy;

import android.util.Base64;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Embedded zero-root local HTTP loopback relay for VW ICAS3 (2995).
 *
 * Why this works with zero Android root and zero iptables/tun0 changes:
 *   - 2995 netd unconditionally permits 127.0.0.1 <-> 127.0.0.1 (all TCP/UDP)
 *     and permits B2C-whitelisted UIDs (like com.luna.music.car) to connect to
 *     VW's IVI B2C HTTP CONNECT proxy at [fd53:7cb8:383:3::108]:50007.
 *   - Soda Music's native media engine (libavmdlv2.so) ignores system HTTP proxy
 *     and calls LocalDNS (failing with UnknownHostException).
 *   - Rewriting CDN URLs inside DataLoaderHelper._removeRepeatUrls() to
 *     http://127.0.0.1:<port>/r/<base64url> eliminates DNS lookups and routes
 *     every audio stream cleanly through [fd53:7cb8:383:3::108]:50007 (with
 *     automatic fallback to 127.0.0.1:10808 AmapClusterBridge).
 */
public final class LocalMediaRelay {
    private static final String TAG = "SodaRelay";

    private static final String PRIMARY_PROXY_HOST = "fd53:7cb8:383:3::108";
    private static final int PRIMARY_PROXY_PORT = 50007;
    private static final String FALLBACK_PROXY_HOST = "127.0.0.1";
    private static final int FALLBACK_PROXY_PORT = 10808;

    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;

    private static final Object LOCK = new Object();
    private static volatile int sPort = -1;
    private static ExecutorService sPool;
    private static final AtomicInteger sReqSeq = new AtomicInteger(0);

    private LocalMediaRelay() {}

    public static String[] rewriteUrls(String[] urls) {
        if (urls == null || urls.length == 0) {
            return urls;
        }
        int port = ensureStarted();
        if (port <= 0) {
            return urls;
        }
        String[] out = new String[urls.length];
        for (int i = 0; i < urls.length; i++) {
            out[i] = rewriteSingleUrl(urls[i], port);
        }
        return out;
    }

    public static String rewriteSingleUrl(String url, int port) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String lower = url.toLowerCase(Locale.US);
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) {
            return url;
        }
        if (lower.startsWith("http://127.0.0.1:") || lower.startsWith("http://localhost:")) {
            return url;
        }
        try {
            byte[] raw = url.getBytes(StandardCharsets.UTF_8);
            String b64 = Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            String rewritten = "http://127.0.0.1:" + port + "/r/" + b64;
            String host = "";
            try {
                host = URI.create(url).getHost();
            } catch (Exception ignored) {}
            Log.i(TAG, "rewrite host=" + host + " -> 127.0.0.1:" + port);
            return rewritten;
        } catch (Throwable t) {
            Log.e(TAG, "rewriteSingleUrl failed", t);
            return url;
        }
    }

    private static int ensureStarted() {
        if (sPort > 0) {
            return sPort;
        }
        synchronized (LOCK) {
            if (sPort > 0) {
                return sPort;
            }
            try {
                final ServerSocket server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
                final int boundPort = server.getLocalPort();
                sPool = Executors.newCachedThreadPool();
                Thread acceptThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Log.i(TAG, "LocalMediaRelay listening on 127.0.0.1:" + boundPort);
                        while (!server.isClosed()) {
                            try {
                                final Socket client = server.accept();
                                sPool.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        handleClient(client);
                                    }
                                });
                            } catch (Throwable t) {
                                Log.w(TAG, "accept error: " + t.getMessage());
                            }
                        }
                    }
                }, "SodaRelay-Accept");
                acceptThread.setDaemon(true);
                acceptThread.start();
                sPort = boundPort;
                return boundPort;
            } catch (Throwable t) {
                Log.e(TAG, "Failed to start LocalMediaRelay", t);
                return -1;
            }
        }
    }

    private static void handleClient(Socket client) {
        int id = sReqSeq.incrementAndGet();
        Socket upstream = null;
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(READ_TIMEOUT_MS);
            BufferedInputStream cin = new BufferedInputStream(client.getInputStream(), 8192);
            OutputStream cout = client.getOutputStream();

            String reqLine = readLine(cin);
            if (reqLine == null || reqLine.isEmpty()) {
                return;
            }
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                writeSimpleError(cout, 400, "Bad Request");
                return;
            }
            String method = parts[0].trim();
            String path = parts[1].trim();

            Map<String, String> reqHeaders = new LinkedHashMap<>();
            String hline;
            while ((hline = readLine(cin)) != null && !hline.isEmpty()) {
                int colon = hline.indexOf(':');
                if (colon > 0) {
                    String k = hline.substring(0, colon).trim();
                    String v = hline.substring(colon + 1).trim();
                    reqHeaders.put(k, v);
                }
            }

            if (!path.startsWith("/r/")) {
                writeSimpleError(cout, 404, "Not Found");
                return;
            }
            String encoded = path.substring(3);
            int qIdx = encoded.indexOf('?');
            if (qIdx >= 0) {
                encoded = encoded.substring(0, qIdx);
            }
            String targetUrl = new String(
                    Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING),
                    StandardCharsets.UTF_8);

            // Follow redirects internally so libavmdlv2.so never gets a hostname redirect
            String currentUrl = targetUrl;
            BufferedInputStream uin = null;
            String statusLine = null;
            List<String> respHeaders = null;
            int statusCode = 0;

            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                URI uri = URI.create(currentUrl);
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.US) : "http";
                boolean isHttps = "https".equals(scheme);
                String host = uri.getHost();
                int port = uri.getPort();
                if (port <= 0) {
                    port = isHttps ? 443 : 80;
                }
                String rawPath = uri.getRawPath();
                if (rawPath == null || rawPath.isEmpty()) {
                    rawPath = "/";
                }
                if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                    rawPath = rawPath + "?" + uri.getRawQuery();
                }

                upstream = openUpstreamSocket(host, port, isHttps);
                OutputStream uout = upstream.getOutputStream();
                uin = new BufferedInputStream(upstream.getInputStream(), 32768);

                StringBuilder reqBuf = new StringBuilder(512);
                String hostHeader = ((isHttps && port == 443) || (!isHttps && port == 80))
                        ? host : (host + ":" + port);
                if (isHttps) {
                    reqBuf.append(method).append(' ').append(rawPath).append(" HTTP/1.1\r\n");
                } else {
                    reqBuf.append(method).append(' ').append(currentUrl).append(" HTTP/1.1\r\n");
                }
                reqBuf.append("Host: ").append(hostHeader).append("\r\n");
                reqBuf.append("Connection: close\r\n");

                for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                    String kl = e.getKey().toLowerCase(Locale.US);
                    if (kl.equals("host") || kl.equals("connection") || kl.equals("proxy-connection")
                            || kl.equals("keep-alive")) {
                        continue;
                    }
                    reqBuf.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
                reqBuf.append("\r\n");
                uout.write(reqBuf.toString().getBytes(StandardCharsets.ISO_8859_1));
                uout.flush();

                statusLine = readLine(uin);
                if (statusLine == null || statusLine.isEmpty()) {
                    throw new IOException("Empty upstream HTTP response from " + host);
                }
                statusCode = parseStatusCode(statusLine);
                respHeaders = new ArrayList<>();
                String location = null;
                String rline;
                while ((rline = readLine(uin)) != null && !rline.isEmpty()) {
                    int colon = rline.indexOf(':');
                    if (colon > 0) {
                        String k = rline.substring(0, colon).trim();
                        String v = rline.substring(colon + 1).trim();
                        String kl = k.toLowerCase(Locale.US);
                        if (kl.equals("location")) {
                            location = v;
                        }
                        if (kl.equals("connection") || kl.equals("proxy-connection") || kl.equals("keep-alive")) {
                            continue;
                        }
                    }
                    respHeaders.add(rline);
                }

                if ((statusCode == 301 || statusCode == 302 || statusCode == 303
                        || statusCode == 307 || statusCode == 308)
                        && location != null && !location.isEmpty() && hop < MAX_REDIRECTS) {
                    closeQuietly(upstream);
                    upstream = null;
                    currentUrl = uri.resolve(location).toString();
                    Log.i(TAG, "req#" + id + " redirect " + statusCode + " -> " + URI.create(currentUrl).getHost());
                    continue;
                }
                break;
            }

            StringBuilder respBuf = new StringBuilder(512);
            respBuf.append(statusLine).append("\r\n");
            for (String h : respHeaders) {
                respBuf.append(h).append("\r\n");
            }
            respBuf.append("Connection: close\r\n\r\n");
            cout.write(respBuf.toString().getBytes(StandardCharsets.ISO_8859_1));
            cout.flush();

            long total = 0;
            if (!"HEAD".equalsIgnoreCase(method) && statusCode != 204 && statusCode != 304) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = uin.read(buf)) != -1) {
                    cout.write(buf, 0, n);
                    total += n;
                }
                cout.flush();
            }
            Log.i(TAG, "req#" + id + " " + method + " " + statusCode + " bytes=" + total
                    + " host=" + safeHost(currentUrl));
        } catch (Throwable t) {
            Log.w(TAG, "req#" + id + " ended: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    private static Socket openUpstreamSocket(String targetHost, int targetPort, boolean isHttps) throws IOException {
        IOException firstErr = null;
        Socket raw = null;
        try {
            raw = connectProxy(PRIMARY_PROXY_HOST, PRIMARY_PROXY_PORT);
        } catch (IOException e) {
            firstErr = e;
            Log.w(TAG, "Primary proxy [" + PRIMARY_PROXY_HOST + "]:" + PRIMARY_PROXY_PORT
                    + " failed (" + e.getMessage() + "), trying fallback "
                    + FALLBACK_PROXY_HOST + ":" + FALLBACK_PROXY_PORT);
            try {
                raw = connectProxy(FALLBACK_PROXY_HOST, FALLBACK_PROXY_PORT);
            } catch (IOException e2) {
                throw new IOException("Both proxies failed: primary=" + firstErr.getMessage()
                        + ", fallback=" + e2.getMessage(), e2);
            }
        }

        if (!isHttps) {
            return raw;
        }

        try {
            String connectReq = "CONNECT " + targetHost + ":" + targetPort + " HTTP/1.1\r\n"
                    + "Host: " + targetHost + ":" + targetPort + "\r\n"
                    + "Proxy-Connection: keep-alive\r\n\r\n";
            OutputStream out = raw.getOutputStream();
            out.write(connectReq.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            InputStream in = raw.getInputStream();
            String status = readLineRaw(in);
            if (status == null || !status.contains(" 200")) {
                throw new IOException("Proxy CONNECT rejected: " + status);
            }
            String line;
            while ((line = readLineRaw(in)) != null && !line.isEmpty()) {
                // drain proxy response headers
            }

            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, targetHost, targetPort, true);
            ssl.setSoTimeout(READ_TIMEOUT_MS);
            ssl.startHandshake();
            return ssl;
        } catch (IOException e) {
            closeQuietly(raw);
            throw e;
        }
    }

    private static Socket connectProxy(String host, int port) throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(InetAddress.getByName(host), port), CONNECT_TIMEOUT_MS);
        s.setSoTimeout(READ_TIMEOUT_MS);
        return s;
    }

    private static int parseStatusCode(String statusLine) {
        try {
            String[] p = statusLine.split(" ");
            if (p.length >= 2) {
                return Integer.parseInt(p[1].trim());
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static String safeHost(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return "?";
        }
    }

    private static String readLine(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
            if (baos.size() > 16384) {
                throw new IOException("Header line too long");
            }
        }
        if (b == -1 && baos.size() == 0) {
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static String readLineRaw(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
            if (baos.size() > 8192) {
                throw new IOException("Proxy header line too long");
            }
        }
        if (b == -1 && baos.size() == 0) {
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void writeSimpleError(OutputStream out, int code, String msg) {
        try {
            String resp = "HTTP/1.1 " + code + " " + msg + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } catch (IOException ignored) {}
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }
}
