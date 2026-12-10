package app.buddy.assistant;

import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Secure entry point for the embedded Tunnel Client Control Plane credential. */
public final class ControlPlaneKeyActivity extends Screen {
    private static final String SECRET_NAME = "tunnel_control_plane_api_key";
    private static final int BG = 0xFF10151D;
    private static final int CARD = 0xFF1B2430;
    private static final int FG = 0xFFF1F5F9;
    private static final int MUTED = 0xFF9AA8B8;
    private static final int GREEN = 0xFF7DD3A7;
    private static final int AMBER = 0xFFFFC46B;

    private TextView status;
    private EditText keyInput;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        render();
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        page.setPadding(pad, dp(22), pad, dp(28));
        scroll.addView(page);

        TextView heading = text(getString(R.string.control_plane_key_title), 22, FG, true);
        page.addView(heading);
        addTop(page, text(getString(R.string.control_plane_key_description), 14, MUTED, false), 6);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setBackgroundColor(CARD);

        status = text("", 14, MUTED, true);
        card.addView(status);
        addTop(card, text(getString(R.string.control_plane_key_security), 13, MUTED, false), 10);

        keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setHint(getString(R.string.control_plane_key_hint));
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setSelectAllOnFocus(false);
        addTop(card, keyInput, 14);

        Button save = new Button(this);
        save.setText(getString(R.string.control_plane_key_save));
        addTop(card, save, 10);
        save.setOnClickListener(v -> saveKey());

        addTop(card, text(getString(R.string.control_plane_key_not_connected), 12, AMBER, false), 14);
        page.addView(card, new LinearLayout.LayoutParams(-1, -2));
        refreshStatus();
        setContentView(scroll);
    }

    private void saveKey() {
        String value = keyInput.getText() == null ? "" : keyInput.getText().toString().trim();
        if (value.isEmpty()) {
            showStatus(getString(R.string.control_plane_key_empty), AMBER);
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                showStatus(getString(R.string.control_plane_key_whitespace), AMBER);
                return;
            }
        }

        String previous = Secrets.get(this, SECRET_NAME);
        boolean hadPrevious = Secrets.has(this, SECRET_NAME);
        try {
            Secrets.put(this, SECRET_NAME, value);
            if (!value.equals(Secrets.get(this, SECRET_NAME))) {
                throw new IllegalStateException("Keystore read-back verification failed");
            }
            keyInput.setText("");
            showStatus(getString(R.string.control_plane_key_saved_verified), GREEN);
        } catch (Exception error) {
            try {
                if (hadPrevious && previous != null) Secrets.put(this, SECRET_NAME, previous);
                else Secrets.remove(this, SECRET_NAME);
            } catch (Exception ignored) { }
            showStatus(getString(R.string.control_plane_key_save_failed), AMBER);
        }
    }

    private void refreshStatus() {
        if (Secrets.has(this, SECRET_NAME) && Secrets.get(this, SECRET_NAME) != null) {
            showStatus(getString(R.string.control_plane_key_saved), GREEN);
        } else if (Secrets.has(this, SECRET_NAME)) {
            showStatus(getString(R.string.control_plane_key_unreadable), AMBER);
        } else {
            showStatus(getString(R.string.control_plane_key_missing), MUTED);
        }
    }

    private void showStatus(String value, int color) {
        status.setText(value);
        status.setTextColor(color);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private void addTop(LinearLayout parent, android.view.View child, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topDp);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
