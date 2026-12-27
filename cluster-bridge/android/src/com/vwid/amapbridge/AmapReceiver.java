package com.vwid.amapbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

public class AmapReceiver extends BroadcastReceiver {
    private static final String TAG = "AmapBridge";
    public static final String ACTION_AMAP = "AUTONAVI_STANDARD_BROADCAST_SEND";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            Log.i(TAG, "BOOT_COMPLETED received, starting BridgeService");
            BridgeService.ensureStarted(context);
            return;
        }
        if (ACTION_AMAP.equals(action)) {
            boolean alreadyRunning = BridgeService.isRunning();
            BridgeService.ensureStarted(context);
            if (!alreadyRunning) {
                Bundle extras = intent.getExtras();
                if (extras != null) {
                    BridgeService.handleAmapBundle(extras);
                }
            }
        }
    }
}
