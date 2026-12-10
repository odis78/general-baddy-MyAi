package app.buddy.assistant;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.os.Bundle;
import java.io.File;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.app.AlertDialog;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import static app.buddy.assistant.Ui.*;

/** User-controlled configuration and start/stop controls for Buddy's autonomous tunnel runtime. */
public final class RuntimeSettingsActivity extends Screen {
    private Button importKey;
    private Button addKey;
    private Button restoreKey;
    private Switch autoStart;
    private TextView savedKey;
    private TextView status;
    private TextView bridgeStatus;
    private TextView droidStatus;
    private TextView reaStatus;
    private Button grantStorageAccess;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        LinearLayout top = row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPaddingRelative(dp(this, 4), dp(this, 4), dp(this, 16), dp(this, 4));
        android.widget.ImageButton back = iconButton(this, R.drawable.ms_arrow_back,
                getString(R.string.perms_back));
        back.setOnClickListener(v -> finish());
        top.addView(back);
        top.addView(title(this, getString(R.string.runtime_settings_title), 18), weight1());
        root.addView(top, full());

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = column(this);
        body.setPaddingRelative(dp(this, 20), dp(this, 8), dp(this, 20), dp(this, 28));
        body.addView(text(this, getString(R.string.runtime_settings_info, McpServer.PORT), 14, MUTED), topGap(8));

        body.addView(sectionLabel(this, getString(R.string.runtime_api_key_label)), topGap(8));
        addKey = button(this, getString(R.string.runtime_add_api_key), true);
        body.addView(addKey, topGap(6));
        addKey.setOnClickListener(v -> promptForApiKey());
        body.addView(text(this, getString(R.string.runtime_add_api_key_info), 12, MUTED), topGap(4));
        restoreKey = button(this, getString(R.string.runtime_restore_previous_key), false);
        body.addView(restoreKey, topGap(8));
        restoreKey.setOnClickListener(v -> confirmRestorePreviousKey());
        importKey = button(this, getString(R.string.runtime_import_api_key), false);
        body.addView(importKey, topGap(8));
        importKey.setOnClickListener(v -> importPendingKey(true));
        body.addView(text(this, getString(R.string.runtime_import_api_key_info), 12, MUTED), topGap(4));
        savedKey = text(this, "", 12, MUTED);
        body.addView(savedKey, topGap(4));
        autoStart = new Switch(this);
        autoStart.setText(getString(R.string.runtime_auto_start));
        autoStart.setTextColor(TEXT);
        autoStart.setTextSize(15);
        autoStart.setChecked(getSharedPreferences("runtime", MODE_PRIVATE).getBoolean("auto_start", true));
        body.addView(autoStart, topGap(18));
        body.addView(text(this, getString(R.string.runtime_auto_start_info), 12, MUTED), topGap(4));

        LinearLayout stateCard = column(this);
        stateCard.setPadding(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12));
        stateCard.setBackground(outlined(this, CARD, 14, OUTLINE, 1));
        stateCard.addView(title(this, getString(R.string.runtime_status), 14));
        status = text(this, "", 13, MUTED);
        stateCard.addView(status, topGap(4));
        stateCard.addView(sectionLabel(this, getString(R.string.runtime_bridge_status_label)), topGap(12));
        bridgeStatus = text(this, "", 13, MUTED);
        stateCard.addView(bridgeStatus, topGap(4));
        stateCard.addView(sectionLabel(this, getString(R.string.runtime_droid_status_label)), topGap(12));
        droidStatus = text(this, "", 13, MUTED);
        stateCard.addView(droidStatus, topGap(4));
        stateCard.addView(sectionLabel(this, getString(R.string.runtime_rea_status_label)), topGap(12));
        reaStatus = text(this, "", 13, MUTED);
        stateCard.addView(reaStatus, topGap(4));
        body.addView(stateCard, topGap(18));

        grantStorageAccess = button(this, getString(R.string.runtime_grant_file_access), true);
        body.addView(grantStorageAccess, topGap(12));
        grantStorageAccess.setOnClickListener(v -> openAllFilesAccessSettings());

        Button start = button(this, getString(R.string.runtime_setup_and_start), true);
        body.addView(start, topGap(14));
        start.setOnClickListener(v -> {
            if (!saveSettings()) return;
            BuddyRuntimeService.start(this);
            Toast.makeText(this, R.string.runtime_toast_started, Toast.LENGTH_SHORT).show();
            refreshStatus();
        });

        Button stop = button(this, getString(R.string.runtime_stop), false);
        body.addView(stop, topGap(8));
        stop.setOnClickListener(v -> {
            BuddyRuntimeService.stop(this);
            Toast.makeText(this, R.string.runtime_toast_stopped, Toast.LENGTH_SHORT).show();
            refreshStatus();
        });

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        FrameLayout frame = new FrameLayout(this);
        frame.setFitsSystemWindows(true);
        frame.addView(root);
        setContentView(protect(frame));
        importPendingKey(false);
        refreshStatus();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private LinearLayout.LayoutParams topGap(int marginDp) {
        LinearLayout.LayoutParams params = full();
        params.topMargin = dp(this, marginDp);
        return params;
    }

    private void openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ignored) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e) {
                Toast.makeText(this, R.string.runtime_file_access_settings_unavailable, Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean saveSettings() {
        File pendingKey = new File(getFilesDir(), "runtime-import/control-plane-key");
        if (pendingKey.exists()) {
            Toast.makeText(this, R.string.runtime_key_import_failed, Toast.LENGTH_LONG).show();
            return false;
        }
        if (!Secrets.has(this, RuntimeProcessLauncher.API_KEY_SECRET)) {
            Toast.makeText(this, R.string.runtime_missing_api_key, Toast.LENGTH_LONG).show();
            return false;
        }
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
                .putBoolean("auto_start", autoStart.isChecked())
                .apply();
        refreshStatus();
        Toast.makeText(this, R.string.runtime_toast_saved, Toast.LENGTH_SHORT).show();
        return true;
    }

    private void confirmRestorePreviousKey() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.runtime_restore_previous_key)
                .setMessage(R.string.runtime_restore_previous_key_info)
                .setNegativeButton(R.string.onphone_cancel, null)
                .setPositiveButton(R.string.runtime_restore_action, (dialog, which) -> {
                    if (RuntimeCredentialImporter.restorePreviousKey(this)) {
                        Toast.makeText(this, R.string.runtime_previous_key_restored, Toast.LENGTH_LONG).show();
                        refreshStatus();
                    } else {
                        Toast.makeText(this, R.string.runtime_key_import_failed, Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void promptForApiKey() {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field.setHint(R.string.runtime_api_key_input_hint);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);

        LinearLayout content = column(this);
        content.setPadding(dp(this, 20), dp(this, 8), dp(this, 20), dp(this, 4));
        content.addView(field, full());
        content.addView(text(this, getString(R.string.runtime_api_key_input_info), 12, MUTED), topGap(8));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.runtime_add_api_key)
                .setView(content)
                .setNegativeButton(R.string.onphone_cancel, null)
                .setPositiveButton(R.string.runtime_api_key_save, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            RuntimeCredentialImporter.Result result =
                    RuntimeCredentialImporter.saveDirect(this, field.getText().toString());
            field.setText("");
            if (result == RuntimeCredentialImporter.Result.SAVED) {
                Toast.makeText(this, R.string.runtime_api_key_saved_direct, Toast.LENGTH_LONG).show();
                refreshStatus();
                dialog.dismiss();
            } else {
                int message = result == RuntimeCredentialImporter.Result.INVALID
                        ? R.string.runtime_api_key_input_invalid : R.string.runtime_key_import_failed;
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }
        }));
        dialog.show();
    }
    private void importPendingKey(boolean notify) {
        RuntimeCredentialImporter.Result result = RuntimeCredentialImporter.importPending(this);
        if (notify) {
            int message = result == RuntimeCredentialImporter.Result.IMPORTED
                    ? R.string.runtime_key_imported
                    : result == RuntimeCredentialImporter.Result.NOT_FOUND
                    ? R.string.runtime_key_import_file_missing
                    : result == RuntimeCredentialImporter.Result.INVALID
                    ? R.string.runtime_key_import_invalid
                    : R.string.runtime_key_import_failed;
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
        refreshStatus();
    }

    private void refreshStatus() {
        if (savedKey == null || status == null) return;
        File pendingKey = new File(getFilesDir(), "runtime-import/control-plane-key");
        savedKey.setText(pendingKey.exists()
                ? getString(R.string.runtime_key_import_failed)
                : Secrets.has(this, RuntimeProcessLauncher.API_KEY_SECRET)
                ? getString(R.string.runtime_api_key_saved)
                : getString(R.string.runtime_status_not_configured));
        String state = getSharedPreferences("runtime", MODE_PRIVATE).getString("state", "STOPPED");
        String detail = getSharedPreferences("runtime", MODE_PRIVATE).getString("detail", "");
        status.setText(getString(R.string.runtime_status_detail,
                detail.isEmpty() ? state : state + " · " + detail));
        String bridgeState = getSharedPreferences("runtime", MODE_PRIVATE).getString("bridge_state", "NOT_STARTED");
        String bridgeDetail = getSharedPreferences("runtime", MODE_PRIVATE).getString("bridge_detail", "");
        bridgeStatus.setText(getString(R.string.runtime_bridge_status_detail,
                bridgeDetail.isEmpty() ? bridgeState : bridgeState + " · " + bridgeDetail));
        String droidState = getSharedPreferences("runtime", MODE_PRIVATE).getString("droidmcp_state", "NOT_STARTED");
        String droidDetail = getSharedPreferences("runtime", MODE_PRIVATE).getString("droidmcp_detail", "");
        droidStatus.setText(getString(R.string.runtime_droid_status_detail,
                droidDetail.isEmpty() ? droidState : droidState + " · " + droidDetail));
        String reaState = getSharedPreferences("runtime", MODE_PRIVATE).getString("rea_state", "NOT_STARTED");
        String reaDetail = getSharedPreferences("runtime", MODE_PRIVATE).getString("rea_detail", "");
        reaStatus.setText(getString(R.string.runtime_rea_status_detail,
                reaDetail.isEmpty() ? reaState : reaState + " · " + reaDetail));
        if (restoreKey != null) {
            restoreKey.setVisibility(RuntimeCredentialImporter.hasPreviousKey(this) ? View.VISIBLE : View.GONE);
        }
        if (grantStorageAccess != null) {
            boolean needsAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager();
            grantStorageAccess.setVisibility(needsAccess ? View.VISIBLE : View.GONE);
        }
    }
}
