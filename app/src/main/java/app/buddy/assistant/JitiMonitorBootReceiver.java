package app.buddy.assistant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import app.jiti.controlcenter.service.MonitorService;

/**
 * Restores the foreground monitor only when the user opted into AutoRecovery
 * and at least one embedded profile was previously selected to run.
 * The runtime controller remains the sole owner of tunnel process lifecycle.
 */
public final class JitiMonitorBootReceiver extends BroadcastReceiver {
    private static final String TAG = "JitiBootRecovery";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!JitiRuntimeController.shouldResumeAfterBoot(context) || MonitorService.running) return;
        try {
            MonitorService.start(context);
        } catch (RuntimeException error) {
            Log.w(TAG, "Foreground monitor could not be resumed", error);
        }
    }
}
