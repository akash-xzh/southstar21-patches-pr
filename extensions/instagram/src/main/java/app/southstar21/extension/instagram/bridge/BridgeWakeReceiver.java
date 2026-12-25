package app.southstar21.extension.instagram.bridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Exported broadcast receiver that lets A-Runner-App wake this clone's localhost bridge
 * silently in the background without opening the Instagram UI.
 */
public final class BridgeWakeReceiver extends BroadcastReceiver {
    public static final String ACTION_START = "app.southstar21.bridge.START";
    public static final String ACTION_STOP = "app.southstar21.bridge.STOP";
    public static final String ACTION_SET_DEVICE = "app.southstar21.bridge.SET_DEVICE";
    private static final String TAG = "BridgeWakeReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_SET_DEVICE.equals(action) && intent != null) {
            Context appCtx = context.getApplicationContext();
            String mode = intent.getStringExtra("mode");
            String profileId = intent.getStringExtra("profile_id");
            int batchSize = intent.getIntExtra("batch_size", 0);
            try {
                DeviceSpoofer.saveConfig(appCtx, mode, profileId, batchSize);
                Log.i(TAG, "Device config updated for " + appCtx.getPackageName()
                        + " -> mode=" + mode + " id=" + profileId + " batch=" + batchSize);
            } catch (Throwable t) {
                Log.w(TAG, "Device config update failed: " + t.getMessage());
            }
        } else if (ACTION_STOP.equals(action)) {
            Log.i(TAG, "Silent stop received for " + context.getPackageName());
            BridgeService.stop(context.getApplicationContext());
        } else if (ACTION_START.equals(action) || action == null) {
            Log.i(TAG, "Silent wake received for " + context.getPackageName());
            Context appCtx = context.getApplicationContext();
            DeviceSpoofer.apply(appCtx);
            BridgeService.setStopped(appCtx, false);
            BridgeService.start(appCtx);
        }
    }
}
