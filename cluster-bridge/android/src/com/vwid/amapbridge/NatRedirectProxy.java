package com.vwid.amapbridge;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自研 NAT-REDIRECT 本地代理（路线 C-nat，不依赖 sing-box）。
 *
 * 流量路径：
 *   iptables -t nat OUTPUT (-m owner --uid-owner <汽水音乐UID> -p tcp) -> REDIRECT 127.0.0.1:10809
 *   -> 本类 accept 后 getsockopt(SO_ORIGINAL_DST) 取原始目的 IP:port
 *   -> 向 HTTP 代理 [fd53:7cb8:383:3::108]:50007 发 CONNECT
 *   -> 双向透传
 *
 * 前提：root 规则（nat REDIRECT + fw_OUTPUT/fw_INPUT 放行 10809）已由
 *       deploy/route-c/nat-redirect.sh 经 do_elevate.sh 注入；本类不含任何提权逻辑。
 * 说明：SO_ORIGINAL_DST 取 fd 依赖隐藏方法 Socket.getFileDescriptor$()（本工程 targetSdk=25，
 *       不受 hidden API 限制）；若换成高 targetSdk 或反射失败，可改 JNI getsockopt(SO_ORIGINAL_DST)。
 */
public class NatRedirectProxy {
    private static final String TAG = "NatRedirectProxy";

    public static final int LISTEN_PORT = 10809;
    public static final String UPSTREAM_HOST = "fd53:7cb8:383:3::108";
    public static final int UPSTREAM_PORT = 50007;

    private static final int SOL_IP = 0;
    private static final int SO_ORIGINAL_DST = 80;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int BUF_SIZE = 16384;

    public static volatile boolean sListening = false;
    public static final AtomicLong sConnTotal = new AtomicLong(0);
    public static final AtomicInteger sConnActive = new AtomicInteger(0);
    public static final AtomicLong sErrors = new AtomicLong(0);
    public static volatile String sLastError = "无";

    private volatile boolean mRunning = false;
    private ServerSocket mServer;
    private Thread mAcceptThread;
    private ThreadPoolExecutor mPool;
    private InetAddress mUpstreamAddr;
    private InetAddress mLoopbackAddr;

    private static final Method sGetFdMethod;
    private static final Method sOsGetsockoptBytes;
    private static final Object sLibcoreOs;
    private static final Method sLibcoreGetsockoptBytes;
    static {
        Method m = null;
        try {
            m = Socket.class.getMethod("getFileDescriptor$");
        } catch (Throwable t) {
            Log.w(TAG, "Socket.getFileDescriptor$ not found: " + t);
        }
        sGetFdMethod = m;

        // getsockoptBytes 是 @hide API，SDK 存根里没有；targetSdk=25 不受 hidden 限制，反射调用
        Method osM = null, libcoreM = null;
        Object libcoreOs = null;
        try {
            osM = Class.forName("android.system.Os")
                    .getMethod("getsockoptBytes", FileDescriptor.class, int.class, int.class);
        } catch (Throwable ignored) {}
        if (osM == null) {
            try {
                Class<?> libcore = Class.forName("libcore.io.Libcore");
                libcoreOs = libcore.getField("os").get(null);
                libcoreM = libcoreOs.getClass()
                        .getMethod("getsockoptBytes", FileDescriptor.class, int.class, int.class);
            } catch (Throwable ignored) {}
        }
        sOsGetsockoptBytes = osM;
        sLibcoreOs = libcoreOs;
        sLibcoreGetsockoptBytes = libcoreM;
    }

    private static byte[] getsockoptBytes(FileDescriptor fd) throws Exception {
        if (sOsGetsockoptBytes != null) {
            return (byte[]) sOsGetsockoptBytes.invoke(null, fd, SOL_IP, SO_ORIGINAL_DST);
        }
        if (sLibcoreGetsockoptBytes != null) {
            return (byte[]) sLibcoreGetsockoptBytes.invoke(sLibcoreOs, fd, SOL_IP, SO_ORIGINAL_DST);
        }
        throw new IllegalStateException("getsockoptBytes unavailable (needs JNI fallback)");
    }

    public void start() {
        if (mRunning) return;
        mRunning = true;
        try {
            mUpstreamAddr = InetAddress.getByName(UPSTREAM_HOST);
            mLoopbackAddr = InetAddress.getByName("127.0.0.1");
        } catch (Exception e) {
            recordError("address init: " + e.getMessage());
            mRunning = false;
            return;
        }

        final AtomicInteger tid = new AtomicInteger(1);
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "NatProxy-" + tid.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        mPool = new ThreadPoolExecutor(4, 128, 30L, TimeUnit.SECONDS,
                new SynchronousQueue<>(), tf,
                (r, ex) -> {
                    sErrors.incrementAndGet();
                    Log.w(TAG, "worker pool saturated");
                });

        mAcceptThread = new Thread(this::acceptLoop, "NatProxyAccept");
        mAcceptThread.setDaemon(true);
        mAcceptThread.start();
        Log.i(TAG, "started 127.0.0.1:" + LISTEN_PORT + " -> [" + UPSTREAM_HOST + "]:" + UPSTREAM_PORT);
    }

    public void stop() {
        mRunning = false;
        sListening = false;
        try { if (mServer != null) mServer.close(); } catch (Exception ignored) {}
        if (mPool != null) mPool.shutdownNow();
        Log.i(TAG, "stopped");
    }

    private void acceptLoop() {
        while (mRunning) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(mLoopbackAddr, LISTEN_PORT), 64);
                mServer = ss;
                sListening = true;
                Log.i(TAG, "listening 127.0.0.1:" + LISTEN_PORT);
                while (mRunning && !ss.isClosed()) {
                    final Socket client = ss.accept();
                    try {
                        mPool.execute(() -> handleClient(client));
                    } catch (Exception e) {
                        closeQuietly(client);
                    }
                }
            } catch (Exception e) {
                sListening = false;
                if (mRunning) {
                    recordError("bind/accept :" + LISTEN_PORT + ": " + e.getMessage());
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                }
            } finally {
                closeQuietly(ss);
            }
        }
    }

    private void handleClient(Socket client) {
        sConnTotal.incrementAndGet();
        sConnActive.incrementAndGet();
        Socket upstream = null;
        try {
            String dest = originalDest(client);
            if (dest == null) {
                recordError("SO_ORIGINAL_DST unavailable");
                return;
            }
            client.setTcpNoDelay(true);
            upstream = new Socket();
            upstream.setTcpNoDelay(true);
            upstream.setKeepAlive(true);
            upstream.connect(new InetSocketAddress(mUpstreamAddr, UPSTREAM_PORT), CONNECT_TIMEOUT_MS);
            upstream.setSoTimeout(CONNECT_TIMEOUT_MS);

            OutputStream uout = upstream.getOutputStream();
            String req = "CONNECT " + dest + " HTTP/1.1\r\nHost: " + dest + "\r\n\r\n";
            uout.write(req.getBytes(StandardCharsets.US_ASCII));
            uout.flush();

            String header = readHttpHeader(upstream.getInputStream());
            if (header == null || !header.contains(" 200 ")) {
                recordError("CONNECT " + dest + " rejected: " + (header == null ? "eof" : header.split("\r\n")[0]));
                return;
            }
            upstream.setSoTimeout(0);

            final InputStream cin = client.getInputStream();
            final OutputStream cout = client.getOutputStream();
            final InputStream uin = upstream.getInputStream();

            Thread upToClient = new Thread(() -> pipe(uin, cout), "NatProxyDown");
            upToClient.setDaemon(true);
            upToClient.start();
            pipe(cin, uout);
        } catch (Exception e) {
            recordError("conn: " + e.getMessage());
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
            sConnActive.decrementAndGet();
        }
    }

    /**
     * 取被 nat REDIRECT 改写的原始目的地址（IPv4 sockaddr_in）。
     * struct sockaddr_in: family(2) + port(2, big-endian) + addr(4) + zero(8)
     */
    private static String originalDest(Socket client) {
        if (sGetFdMethod == null) return null;
        try {
            FileDescriptor fd = (FileDescriptor) sGetFdMethod.invoke(client);
            if (fd == null) return null;
            byte[] sa = getsockoptBytes(fd);
            if (sa == null || sa.length < 8) return null;
            int port = ((sa[2] & 0xff) << 8) | (sa[3] & 0xff);
            String ip = (sa[4] & 0xff) + "." + (sa[5] & 0xff) + "." + (sa[6] & 0xff) + "." + (sa[7] & 0xff);
            if (port == 0) return null;
            return ip + ":" + port;
        } catch (Throwable t) {
            recordError("getsockopt: " + t);
            return null;
        }
    }

    private static String readHttpHeader(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        int b;
        while ((b = in.read()) != -1) {
            buf.write(b);
            int n = buf.size();
            if (n >= 4) {
                byte[] a = buf.toByteArray();
                if (a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') break;
            }
            if (n > 8192) return null;
        }
        return buf.toString("US-ASCII");
    }

    private static void pipe(InputStream in, OutputStream out) {
        byte[] buf = new byte[BUF_SIZE];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    private static void recordError(String msg) {
        sErrors.incrementAndGet();
        sLastError = msg;
        Log.w(TAG, msg);
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (Exception ignored) {}
    }
}
