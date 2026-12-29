package com.vwid.amapbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class BridgeService extends Service {
    private static final String TAG = "AmapBridge";
    public static final int PORT = 39003;
    private static final String CHANNEL_ID = "amap_bridge_ch";

    private static volatile boolean sRunning = false;
    private static final Set<ClientWriter> sClients = new CopyOnWriteArraySet<>();
    private static final ExecutorService sSendExec = Executors.newSingleThreadExecutor();
    public static final AtomicLong sEventCount = new AtomicLong(0);
    public static volatile String sLastJson = "{\"event\":\"init\",\"active\":false}";
    public static volatile String sLastSummary = "等待高德导航开始...";
    private static volatile boolean sNavActive = false;

    private ServerSocket mServerSocket;
    private Thread mAcceptThread;
    private Thread mHeartbeatThread;
    private BroadcastReceiver mDynReceiver;
    private LocalProxyRelay mProxyRelay;
    private NatRedirectProxy mNatProxy;

    private static class ClientWriter {
        final Socket socket;
        final BufferedWriter writer;

        ClientWriter(Socket s) throws Exception {
            this.socket = s;
            this.writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
        }

        synchronized void sendLine(String line) throws Exception {
            writer.write(line);
            writer.write('\n');
            writer.flush();
        }

        void closeQuietly() {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    public static boolean isRunning() {
        return sRunning;
    }

    public static void ensureStarted(Context ctx) {
        if (sRunning) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), BridgeService.class);
            ctx.getApplicationContext().startService(i);
        } catch (Exception e) {
            Log.e(TAG, "ensureStarted failed: " + e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sRunning = true;
        startForegroundSafe();
        registerDynamicReceiver();
        startServer();
        startHeartbeat();
        mProxyRelay = new LocalProxyRelay();
        mProxyRelay.start();
        mNatProxy = new NatRedirectProxy();
        mNatProxy.start();
        Log.i(TAG, "BridgeService created on port " + PORT + " + local proxy 10808/18883 + nat-redirect 10809");
    }

    private void startForegroundSafe() {
        try {
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "AmapClusterBridge", NotificationManager.IMPORTANCE_MIN);
                    ch.setSound(null, null);
                    ch.enableLights(false);
                    ch.enableVibration(false);
                    nm.createNotificationChannel(ch);
                }
                b = new Notification.Builder(this, CHANNEL_ID);
            } else {
                b = new Notification.Builder(this);
            }
            Notification n = b
                .setContentTitle("高德仪表联动")
                .setContentText("运行中 (仪表:" + PORT + " / 网络:10808,18883)")
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setOngoing(true)
                .build();
            startForeground(1001, n);
        } catch (Exception e) {
            Log.w(TAG, "startForegroundSafe warning: " + e);
        }
    }

    private void registerDynamicReceiver() {
        mDynReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null && intent.getExtras() != null) {
                    handleAmapBundle(intent.getExtras());
                }
            }
        };
        IntentFilter filter = new IntentFilter(AmapReceiver.ACTION_AMAP);
        registerReceiver(mDynReceiver, filter);
    }

    private void startServer() {
        mAcceptThread = new Thread(() -> {
            while (sRunning) {
                try {
                    // Dual-stack IPv6 wildcard [::]:39003 accepts IPv6 from AGL (fd53:7cb8:383:3::108) and IPv4 localhost
                    InetAddress bindAddr = Inet6Address.getByName("::");
                    mServerSocket = new ServerSocket();
                    mServerSocket.setReuseAddress(true);
                    mServerSocket.bind(new java.net.InetSocketAddress(bindAddr, PORT), 8);
                    Log.i(TAG, "Listening on [::]:" + PORT);
                    while (sRunning && !mServerSocket.isClosed()) {
                        Socket client = mServerSocket.accept();
                        client.setTcpNoDelay(true);
                        Log.i(TAG, "Client connected: " + client.getRemoteSocketAddress());
                        ClientWriter cw = new ClientWriter(client);
                        sClients.add(cw);
                        final String snapshot = sLastJson;
                        sSendExec.execute(() -> {
                            try {
                                cw.sendLine("{\"event\":\"hello\",\"port\":" + PORT + ",\"active\":" + sNavActive + "}");
                                if (sNavActive && snapshot != null) {
                                    cw.sendLine(snapshot);
                                }
                            } catch (Exception e) {
                                sClients.remove(cw);
                                cw.closeQuietly();
                            }
                        });
                    }
                } catch (Exception e) {
                    Log.e(TAG, "ServerSocket error: " + e);
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
                }
            }
        }, "BridgeAccept");
        mAcceptThread.setDaemon(true);
        mAcceptThread.start();
    }

    private void startHeartbeat() {
        mHeartbeatThread = new Thread(() -> {
            while (sRunning) {
                try {
                    Thread.sleep(3000);
                    if (!sClients.isEmpty()) {
                        broadcastLine("{\"event\":\"hb\",\"active\":" + sNavActive + ",\"ts\":" + System.currentTimeMillis() + "}");
                    }
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }, "BridgeHeartbeat");
        mHeartbeatThread.setDaemon(true);
        mHeartbeatThread.start();
    }

    public static void handleAmapBundle(Bundle extras) {
        try {
            int keyType = extras.getInt("KEY_TYPE", -1);
            if (keyType == 10001) {
                int icon = extras.getInt("ICON", 0);
                int newIcon = extras.getInt("NEW_ICON", 0);
                int segRemainDis = extras.getInt("SEG_REMAIN_DIS", -1);
                int segRemainTime = extras.getInt("SEG_REMAIN_TIME", -1);
                int routeRemainDis = extras.getInt("ROUTE_REMAIN_DIS", -1);
                int routeRemainTime = extras.getInt("ROUTE_REMAIN_TIME", -1);
                int progress = extras.getInt("NEXT_ROAD_PROGRESS_PERCENT", 0);
                int roundAboutNum = extras.getInt("ROUNG_ABOUT_NUM", 0);
                int roundAllNum = extras.getInt("ROUND_ALL_NUM", 0);
                int navType = extras.getInt("TYPE", 0);
                int segAssist = extras.getInt("SEG_ASSISTANT_ACTION", 0);
                String curRoad = safeStr(extras.getString("CUR_ROAD_NAME"));
                String nextRoad = safeStr(extras.getString("NEXT_ROAD_NAME"));
                String endPoi = safeStr(extras.getString("endPOIName"));

                sNavActive = true;
                JSONObject obj = new JSONObject();
                obj.put("event", "tbt");
                obj.put("keyType", 10001);
                obj.put("active", true);
                obj.put("icon", icon);
                obj.put("newIcon", newIcon);
                obj.put("segRemainDis", segRemainDis);
                obj.put("segRemainTime", segRemainTime);
                obj.put("routeRemainDis", routeRemainDis);
                obj.put("routeRemainTime", routeRemainTime);
                obj.put("progress", progress);
                obj.put("roundAboutNum", roundAboutNum);
                obj.put("roundAllNum", roundAllNum);
                obj.put("navType", navType);
                obj.put("segAssist", segAssist);
                obj.put("curRoad", curRoad);
                obj.put("nextRoad", nextRoad);
                obj.put("endPoi", endPoi);
                obj.put("ts", System.currentTimeMillis());

                String line = obj.toString();
                sLastJson = line;
                sEventCount.incrementAndGet();
                sLastSummary = "TBT icon=" + icon + " dist=" + segRemainDis + "m -> " + nextRoad;
                broadcastLine(line);
            } else if (keyType == 10019) {
                int state = extras.getInt("EXTRA_STATE", -1);
                int curState = extras.getInt("EXTRA_CURRENT_STATE", -1);
                int effective = state != -1 ? state : curState;
                // Gaode states: 8=start nav, 10=start sim, 9=stop nav, 12=stop sim, 39=arrived/end, 2=bg
                if (effective == 8 || effective == 10) {
                    sNavActive = true;
                } else if (effective == 9 || effective == 12 || effective == 39) {
                    sNavActive = false;
                }
                JSONObject obj = new JSONObject();
                obj.put("event", "state");
                obj.put("keyType", 10019);
                obj.put("state", effective);
                obj.put("active", sNavActive);
                obj.put("ts", System.currentTimeMillis());

                String line = obj.toString();
                if (!sNavActive) sLastJson = line;
                sEventCount.incrementAndGet();
                sLastSummary = "STATE=" + effective + " active=" + sNavActive;
                broadcastLine(line);
            }
        } catch (Exception e) {
            Log.e(TAG, "handleAmapBundle error: " + e);
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private static void broadcastLine(final String line) {
        if (sClients.isEmpty()) return;
        sSendExec.execute(() -> {
            Iterator<ClientWriter> it = sClients.iterator();
            while (it.hasNext()) {
                ClientWriter cw = it.next();
                try {
                    cw.sendLine(line);
                } catch (Exception e) {
                    sClients.remove(cw);
                    cw.closeQuietly();
                }
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        if (mProxyRelay != null) {
            mProxyRelay.stop();
        }
        if (mNatProxy != null) {
            mNatProxy.stop();
        }
        if (mDynReceiver != null) {
            try { unregisterReceiver(mDynReceiver); } catch (Exception ignored) {}
        }
        try { if (mServerSocket != null) mServerSocket.close(); } catch (Exception ignored) {}
        for (ClientWriter cw : sClients) cw.closeQuietly();
        sClients.clear();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
