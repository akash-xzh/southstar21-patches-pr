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
    private static final String TAG = "BridgeWakeReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            Log.i(TAG, "Silent stop received for " + context.getPackageName());
            BridgeService.stop(context.getApplicationContext());
        } else if (ACTION_START.equals(action) || action == null) {
            Log.i(TAG, "Silent wake received for " + context.getPackageName());
            Context appCtx = context.getApplicationContext();
            BridgeService.setStopped(appCtx, false);
            BridgeService.start(appCtx);
        }
    }
}
