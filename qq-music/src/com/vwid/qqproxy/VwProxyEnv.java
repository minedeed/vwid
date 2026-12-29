package com.vwid.qqproxy;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Installs native proxy environment variables (http_proxy / https_proxy / no_proxy)
 * and Java proxy system properties so both Java and native network stacks route
 * through an HTTP proxy, mirroring the vehicle setup.
 *
 * Priority:
 *   1. Local bridge 127.0.0.1:10808 (AmapClusterBridge / 高德代理桥, already B2C whitelisted,
 *      forwards to [fd53:7cb8:383:3::108]:50007) -- reachable on the head unit for any UID;
 *   2. Android global setting "http_proxy" (e.g. 127.0.0.1:10808 in the phone test env);
 *   3. Vehicle IVI B2C proxy fallback: http://[fd53:7cb8:383:3::108]:50007
 */
public final class VwProxyEnv {
    private static final String TAG = "QQProxyEnv";
    private static final String BRIDGE_HOST = "127.0.0.1";
    private static final int BRIDGE_PORT = 10808;
    private static final String DEFAULT_PROXY = "http://[fd53:7cb8:383:3::108]:50007";
    private static volatile boolean sInstalled = false;

    private VwProxyEnv() {}

    public static void install(Context ctx) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            String p = null;
            if (probe(BRIDGE_HOST, BRIDGE_PORT)) {
                p = "http://" + BRIDGE_HOST + ":" + BRIDGE_PORT;
            }
            if (p == null && ctx != null) {
                try {
                    p = Settings.Global.getString(ctx.getContentResolver(), "http_proxy");
                } catch (Throwable ignored) {}
            }
            if (p != null) {
                p = p.trim();
            }
            if (p == null || p.isEmpty() || "null".equals(p)) {
                p = DEFAULT_PROXY;
            } else if (!p.contains("://")) {
                p = "http://" + p;
            }
            android.system.Os.setenv("http_proxy", p, true);
            android.system.Os.setenv("https_proxy", p, true);
            android.system.Os.setenv("no_proxy", "127.0.0.1,localhost,::1", true);
            applyJavaProxy(p);
            Log.i(TAG, "native proxy env installed: " + p);
        } catch (Throwable t) {
            Log.e(TAG, "native proxy env install failed", t);
        }
    }

    private static boolean probe(String host, int port) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 300);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (s != null) {
                    s.close();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void applyJavaProxy(String p) {
        try {
            String hostPort = p;
            int idx = hostPort.indexOf("://");
            if (idx >= 0) {
                hostPort = hostPort.substring(idx + 3);
            }
            int slash = hostPort.indexOf('/');
            if (slash >= 0) {
                hostPort = hostPort.substring(0, slash);
            }
            int at = hostPort.lastIndexOf('@');
            if (at >= 0) {
                hostPort = hostPort.substring(at + 1);
            }
            String host;
            String port;
            if (hostPort.startsWith("[")) {
                int end = hostPort.indexOf(']');
                host = hostPort.substring(1, end);
                port = hostPort.substring(end + 2);
            } else {
                int c = hostPort.lastIndexOf(':');
                host = hostPort.substring(0, c);
                port = hostPort.substring(c + 1);
            }
            System.setProperty("http.proxyHost", host);
            System.setProperty("http.proxyPort", port);
            System.setProperty("https.proxyHost", host);
            System.setProperty("https.proxyPort", port);
            Log.i(TAG, "java proxy props: " + host + ":" + port);
        } catch (Throwable t) {
            Log.w(TAG, "java proxy props failed: " + t);
        }
    }
}
