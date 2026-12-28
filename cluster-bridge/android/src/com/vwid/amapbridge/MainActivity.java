package com.vwid.amapbridge;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private TextView mStatus;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mRefresh = new Runnable() {
        @Override
        public void run() {
            if (mStatus != null) {
                mStatus.setText(
                    "高德仪表联动 & 极简网络桥 (v1.1.0)\n\n"
                    + "【仪表 / ID.Light 桥接】\n"
                    + "  监听端口: [::]:" + BridgeService.PORT + "\n"
                    + "  已收高德事件: " + BridgeService.sEventCount.get() + "\n"
                    + "  最新状态: " + BridgeService.sLastSummary + "\n\n"
                    + "【高德极简网络代理 (免 sing-box)】\n"
                    + "  HTTP代理 127.0.0.1:" + LocalProxyRelay.HTTP_PROXY_PORT
                    + " [" + (LocalProxyRelay.sHttpListening ? "运行中" : "未就绪") + "]"
                    + " 活跃:" + LocalProxyRelay.sHttpConnActive.get()
                    + " / 累计:" + LocalProxyRelay.sHttpConnTotal.get() + "\n"
                    + "  发送隧道 127.0.0.1:" + LocalProxyRelay.MQTT_TUNNEL_PORT
                    + " [" + (LocalProxyRelay.sMqttListening ? "运行中" : "未就绪") + "]"
                    + " 活跃:" + LocalProxyRelay.sMqttConnActive.get()
                    + " / 累计:" + LocalProxyRelay.sMqttConnTotal.get() + "\n"
                    + "  上游错误: " + LocalProxyRelay.sUpstreamErrors.get()
                    + " (" + LocalProxyRelay.sLastError + ")\n\n"
                    + "本界面可直接返回后台，开机自动运行。"
                );
            }
            mHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BridgeService.ensureStarted(this);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.parseColor("#11161F"));
        layout.setPadding(48, 48, 48, 48);

        mStatus = new TextView(this);
        mStatus.setTextColor(Color.WHITE);
        mStatus.setTextSize(20);
        layout.addView(mStatus);
        setContentView(layout);
    }

    @Override
    protected void onResume() {
        super.onResume();
        mHandler.post(mRefresh);
    }

    @Override
    protected void onPause() {
        mHandler.removeCallbacks(mRefresh);
        super.onPause();
    }
}
