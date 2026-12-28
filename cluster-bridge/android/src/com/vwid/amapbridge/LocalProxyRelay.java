package com.vwid.amapbridge;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ultra-lightweight IPv4 -> VW B2C IPv6 proxy relay for Gaode Auto 9.x:
 *  - 127.0.0.1:10808 -> transparent TCP relay to [fd53:7cb8:383:3::108]:50007 (HTTP & HTTPS CONNECT proxy)
 *  - 127.0.0.1:18883 -> HTTP CONNECT cmg.amap.com:443 via [fd53:7cb8:383:3::108]:50007 (Send2Car MQTT over TLS)
 *
 * Replaces 250 MB sing-box with < 1 MB overhead inside BridgeService.
 */
public class LocalProxyRelay {
    private static final String TAG = "AmapProxy";

    public static final int HTTP_PROXY_PORT = 10808;
    public static final int MQTT_TUNNEL_PORT = 18883;

    public static final String UPSTREAM_HOST = "fd53:7cb8:383:3::108";
    public static final int UPSTREAM_PORT = 50007;

    public static final String MQTT_TARGET_HOST = "cmg.amap.com";
    public static final int MQTT_TARGET_PORT = 443;

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int HTTP_IDLE_TIMEOUT_MS = 120_000;
    private static final int BUF_SIZE = 16384;

    private static final byte[] BAD_GATEWAY_RESP = (
        "HTTP/1.1 502 Bad Gateway\r\n" +
        "Content-Type: text/plain\r\n" +
        "Content-Length: 11\r\n" +
        "Connection: close\r\n\r\n" +
        "Bad Gateway"
    ).getBytes(StandardCharsets.US_ASCII);

    public static volatile boolean sHttpListening = false;
    public static volatile boolean sMqttListening = false;
    public static final AtomicLong sHttpConnTotal = new AtomicLong(0);
    public static final AtomicInteger sHttpConnActive = new AtomicInteger(0);
    public static final AtomicLong sMqttConnTotal = new AtomicLong(0);
    public static final AtomicInteger sMqttConnActive = new AtomicInteger(0);
    public static final AtomicLong sUpstreamErrors = new AtomicLong(0);
    public static volatile String sLastError = "无";

    private volatile boolean mRunning = false;
    private ServerSocket mHttpServer;
    private ServerSocket mMqttServer;
    private Thread mHttpAcceptThread;
    private Thread mMqttAcceptThread;
    private ThreadPoolExecutor mPool;
    private InetAddress mUpstreamAddr;
    private InetAddress mLoopbackAddr;

    public void start() {
        if (mRunning) return;
        mRunning = true;

        try {
            mUpstreamAddr = InetAddress.getByName(UPSTREAM_HOST);
            mLoopbackAddr = InetAddress.getByName("127.0.0.1");
        } catch (Exception e) {
            recordError("Address init failed: " + e.getMessage());
            Log.e(TAG, "Address init failed", e);
            return;
        }

        final AtomicInteger tid = new AtomicInteger(1);
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "ProxyWorker-" + tid.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        mPool = new ThreadPoolExecutor(
            4, 256, 30L, TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            tf,
            (r, executor) -> {
                sUpstreamErrors.incrementAndGet();
                Log.w(TAG, "Proxy worker pool saturated, rejecting connection");
            }
        );

        mHttpAcceptThread = new Thread(() -> acceptLoop(HTTP_PROXY_PORT, false), "HttpProxyAccept");
        mHttpAcceptThread.setDaemon(true);
        mHttpAcceptThread.start();

        mMqttAcceptThread = new Thread(() -> acceptLoop(MQTT_TUNNEL_PORT, true), "MqttTunnelAccept");
        mMqttAcceptThread.setDaemon(true);
        mMqttAcceptThread.start();

        Log.i(TAG, "LocalProxyRelay started (10808 + 18883 -> [" + UPSTREAM_HOST + "]:" + UPSTREAM_PORT + ")");
    }

    public void stop() {
        mRunning = false;
        sHttpListening = false;
        sMqttListening = false;
        closeQuietly(mHttpServer);
        closeQuietly(mMqttServer);
        if (mPool != null) {
            mPool.shutdownNow();
        }
        Log.i(TAG, "LocalProxyRelay stopped");
    }

    private void acceptLoop(final int port, final boolean isMqtt) {
        while (mRunning) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(mLoopbackAddr, port), 64);
                if (isMqtt) {
                    mMqttServer = ss;
                    sMqttListening = true;
                } else {
                    mHttpServer = ss;
                    sHttpListening = true;
                }
                Log.i(TAG, "Listening on 127.0.0.1:" + port + (isMqtt ? " (MQTT CONNECT)" : " (HTTP/HTTPS)"));

                while (mRunning && !ss.isClosed()) {
                    final Socket client = ss.accept();
                    try {
                        mPool.execute(() -> {
                            if (isMqtt) {
                                handleMqttClient(client);
                            } else {
                                handleHttpClient(client);
                            }
                        });
                    } catch (Exception e) {
                        closeQuietly(client);
                    }
                }
            } catch (Exception e) {
                if (isMqtt) sMqttListening = false;
                else sHttpListening = false;
                if (mRunning) {
                    recordError("Bind :" + port + " failed: " + e.getMessage());
                    Log.w(TAG, "Accept/bind error on :" + port + ": " + e.getMessage());
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                }
            } finally {
                closeQuietly(ss);
            }
        }
    }

    private Socket connectUpstream(int soTimeoutMs) throws IOException {
        Socket upstream = new Socket();
        upstream.setTcpNoDelay(true);
        upstream.setKeepAlive(true);
        upstream.connect(new InetSocketAddress(mUpstreamAddr, UPSTREAM_PORT), CONNECT_TIMEOUT_MS);
        if (soTimeoutMs > 0) {
            upstream.setSoTimeout(soTimeoutMs);
        }
        return upstream;
    }

    private void handleHttpClient(Socket client) {
        sHttpConnTotal.incrementAndGet();
        sHttpConnActive.incrementAndGet();
        Socket upstream = null;
        try {
            client.setTcpNoDelay(true);
            client.setKeepAlive(true);
            client.setSoTimeout(HTTP_IDLE_TIMEOUT_MS);

            try {
                upstream = connectUpstream(HTTP_IDLE_TIMEOUT_MS);
            } catch (IOException e) {
                recordError("HTTP upstream: " + e.getMessage());
                try {
                    client.getOutputStream().write(BAD_GATEWAY_RESP);
                    client.getOutputStream().flush();
                } catch (Exception ignored) {}
                return;
            }

            relayBidirectional(client, upstream, true);
        } catch (Exception e) {
            // Normal client reset/timeout
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
            sHttpConnActive.decrementAndGet();
        }
    }

    private void handleMqttClient(Socket client) {
        sMqttConnTotal.incrementAndGet();
        sMqttConnActive.incrementAndGet();
        Socket upstream = null;
        try {
            client.setTcpNoDelay(true);
            client.setKeepAlive(true);
            client.setSoTimeout(0);

            upstream = connectUpstream(CONNECT_TIMEOUT_MS);
            OutputStream upOut = upstream.getOutputStream();
            InputStream upIn = upstream.getInputStream();

            String connectReq =
                "CONNECT " + MQTT_TARGET_HOST + ":" + MQTT_TARGET_PORT + " HTTP/1.1\r\n" +
                "Host: " + MQTT_TARGET_HOST + ":" + MQTT_TARGET_PORT + "\r\n" +
                "Proxy-Connection: Keep-Alive\r\n\r\n";
            upOut.write(connectReq.getBytes(StandardCharsets.US_ASCII));
            upOut.flush();

            String statusLine = readHttpConnectResponse(upIn);
            if (!isHttp200(statusLine)) {
                recordError("MQTT CONNECT rejected: " + statusLine);
                Log.w(TAG, "MQTT CONNECT failed: " + statusLine);
                return;
            }

            // Switch upstream to persistent mode for long-lived MQTT TLS session
            upstream.setSoTimeout(0);
            relayBidirectional(client, upstream, false);
        } catch (Exception e) {
            recordError("MQTT tunnel: " + e.getMessage());
            Log.w(TAG, "MQTT tunnel error: " + e.getMessage());
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
            sMqttConnActive.decrementAndGet();
        }
    }

    /**
     * Reads HTTP response headers byte-by-byte until CRLFCRLF without over-reading
     * any trailing TLS bytes from the stream.
     */
    private static String readHttpConnectResponse(InputStream in) throws IOException {
        ByteArrayOutputStream hdr = new ByteArrayOutputStream(256);
        int state = 0;
        int b;
        while ((b = in.read()) != -1) {
            hdr.write(b);
            if (hdr.size() > 8192) {
                throw new IOException("CONNECT response header too large");
            }
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        if (state != 3) {
            throw new IOException("EOF before end of CONNECT response headers");
        }
        String text = new String(hdr.toByteArray(), StandardCharsets.US_ASCII);
        int eol = text.indexOf("\r\n");
        return eol >= 0 ? text.substring(0, eol) : text;
    }

    private static boolean isHttp200(String statusLine) {
        if (statusLine == null || !statusLine.startsWith("HTTP/")) return false;
        String[] parts = statusLine.split(" ");
        return parts.length >= 2 && "200".equals(parts[1]);
    }

    private void relayBidirectional(final Socket client, final Socket upstream, final boolean isHttp) {
        final CountDownLatch done = new CountDownLatch(1);
        try {
            mPool.execute(() -> {
                try {
                    pump(upstream, client, false);
                } finally {
                    closeQuietly(client);
                    done.countDown();
                }
            });
            pump(client, upstream, isHttp);
            // Wait for reverse pump (upstream -> client) to drain remaining response bytes
            try {
                done.await(isHttp ? 15 : 5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {}
        } catch (Exception e) {
            closeQuietly(client);
            closeQuietly(upstream);
        }
    }

    private static void pump(Socket src, Socket dst, boolean allowUpstreamFinish) {
        byte[] buf = new byte[BUF_SIZE];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
            if (allowUpstreamFinish) {
                // Do NOT call dst.shutdownOutput(): VW http-gateway aborts with HTTP 500
                // if client FIN arrives before response completes. Shorten dst timeout instead.
                try { dst.setSoTimeout(5000); } catch (Exception ignored) {}
            } else {
                closeQuietly(dst);
            }
        } catch (IOException e) {
            closeQuietly(dst);
        }
    }

    private static void recordError(String msg) {
        sUpstreamErrors.incrementAndGet();
        sLastError = msg == null ? "unknown" : msg;
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static void closeQuietly(ServerSocket ss) {
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
    }
}
