package net.typeblog.shelter.ps;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;

public class LockActivity extends FragmentActivity {
    private static final int PIN_LEN = 6;
    private PrivateSpace.Vault vault;
    private final StringBuilder entry = new StringBuilder();
    private String first;
    private boolean busy, pwMode, relock;

    private TextView title, subtitle, err, toggle;
    private LinearLayout dotsRow, keypad, pwBox;
    private EditText pwField;
    private ProgressBar progress;
    private final List<View> dots = new ArrayList<View>();

    private int dp(int v) { return PrivateSpace.Ui.dp(this, v); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        PrivateSpace.Ui.style(this);
        vault = PrivateSpace.vault(this);
        relock = getIntent().getBooleanExtra("relock", false);
        PrivateSpace.Guard.lockShowing = true;
        if (isProfileOwner() || vault.isUnlocked()) {
            proceed();
            return;
        }
        setContentView(buildUi());
        refreshTexts();
        updateDots();
        if (vault.isSetup() && vault.biometricEnabled()) {
            getWindow().getDecorView().post(new Runnable() {
                @Override public void run() { bio(); }
            });
        }
    }

    @Override
    protected void onDestroy() {
        PrivateSpace.Guard.lockShowing = false;
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    private boolean isProfileOwner() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isProfileOwnerApp(getPackageName());
    }

    private void proceed() {
        if (!relock) {
            try {
                startActivity(new Intent(this, Class.forName(LauncherTarget.NAME)));
            } catch (Exception e) {
                // original start screen not found; nothing else to open
            }
        }
        finish();
    }

    private View buildUi() {
        int fg = PrivateSpace.Ui.fg(this);
        int sub = PrivateSpace.Ui.sub(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(PrivateSpace.Ui.bg(this));
        root.setPadding(dp(24), dp(56), dp(24), dp(24));

        FrameLayout badge = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(PrivateSpace.Ui.ACCENT);
        badge.setBackground(circle);
        ImageView icon = new ImageView(this);
        icon.setImageResource(android.R.drawable.ic_lock_idle_lock);
        icon.setColorFilter(Color.WHITE);
        badge.addView(icon, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        root.addView(badge, new LinearLayout.LayoutParams(dp(64), dp(64)));

        title = new TextView(this);
        title.setTextSize(24f);
        title.setTextColor(fg);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(18), 0, 0);
        subtitle = new TextView(this);
        subtitle.setTextSize(14f);
        subtitle.setTextColor(sub);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(6), 0, dp(26));
        root.addView(title);
        root.addView(subtitle);

        dotsRow = new LinearLayout(this);
        dotsRow.setOrientation(LinearLayout.HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        for (int i = 0; i < PIN_LEN; i++) {
            View d = new View(this);
            dots.add(d);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(14), dp(14));
            lp.setMargins(dp(8), 0, dp(8), 0);
            dotsRow.addView(d, lp);
        }
        root.addView(dotsRow);
        root.addView(new View(this), new LinearLayout.LayoutParams(1, dp(26)));

        keypad = new LinearLayout(this);
        keypad.setOrientation(LinearLayout.VERTICAL);
        keypad.setGravity(Gravity.CENTER_HORIZONTAL);
        String[][] rows = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}};
        for (String[] r : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (final String d : r) {
                row.addView(key(d, 26f, false, new Runnable() {
                    @Override public void run() { tap(d); }
                }));
            }
            keypad.addView(row);
        }
        LinearLayout last = new LinearLayout(this);
        last.setOrientation(LinearLayout.HORIZONTAL);
        boolean bioOn = vault.isSetup() && vault.biometricEnabled();
        last.addView(key("Finger-\nprint", 11f, true, bioOn ? new Runnable() {
            @Override public void run() { bio(); }
        } : null));
        last.addView(key("0", 26f, false, new Runnable() {
            @Override public void run() { tap("0"); }
        }));
        last.addView(key("\u232B", 22f, false, new Runnable() {
            @Override public void run() { back(); }
        }));
        keypad.addView(last);
        root.addView(keypad);

        pwBox = new LinearLayout(this);
        pwBox.setOrientation(LinearLayout.VERTICAL);
        pwBox.setVisibility(View.GONE);
        pwField = new EditText(this);
        pwField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pwField.setHint("Password");
        pwField.setTextColor(fg);
        pwField.setHintTextColor(sub);
        pwBox.addView(pwField, new LinearLayout.LayoutParams(dp(280), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button go = new Button(this);
        go.setText("Continue");
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) submit(pwField.getText().toString()); }
        });
        pwBox.addView(go);
        root.addView(pwBox);

        progress = new ProgressBar(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(26), dp(26));
        plp.setMargins(0, dp(14), 0, 0);
        root.addView(progress, plp);

        err = new TextView(this);
        err.setTextSize(14f);
        err.setTextColor(PrivateSpace.Ui.ERROR);
        err.setGravity(Gravity.CENTER);
        err.setPadding(0, dp(8), 0, dp(8));
        root.addView(err);

        toggle = new TextView(this);
        toggle.setTextSize(14f);
        toggle.setTextColor(PrivateSpace.Ui.ACCENT);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(16), dp(12), dp(16), dp(12));
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (busy) return;
                pwMode = !pwMode;
                entry.setLength(0);
                pwField.setText("");
                err.setText("");
                dotsRow.setVisibility(pwMode ? View.GONE : View.VISIBLE);
                keypad.setVisibility(pwMode ? View.GONE : View.VISIBLE);
                pwBox.setVisibility(pwMode ? View.VISIBLE : View.GONE);
                refreshTexts();
                updateDots();
            }
        });
        root.addView(toggle);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(PrivateSpace.Ui.bg(this));
        sv.addView(root);
        return sv;
    }

    private View key(String label, float size, boolean hint, final Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(size);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(hint ? PrivateSpace.Ui.sub(this) : PrivateSpace.Ui.fg(this));
        if (onClick != null) {
            tv.setClickable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onClick.run(); }
            });
            TypedValue out = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true);
            tv.setBackgroundResource(out.resourceId);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(76), dp(76));
        lp.setMargins(dp(6), dp(4), dp(6), dp(4));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void refreshTexts() {
        boolean setup = !vault.isSetup();
        if (setup) {
            title.setText(first == null ? "Create a PIN" : "Confirm your PIN");
            subtitle.setText(first == null
                    ? (pwMode ? "Choose a password (6+ characters)" : "Choose a 6-digit PIN")
                    : "Enter it once more");
        } else {
            title.setText("Private Space");
            subtitle.setText(pwMode ? "Enter your password" : "Enter your PIN to unlock");
        }
        toggle.setText(pwMode ? "Use PIN instead" : "Use a password instead");
    }

    private void updateDots() {
        for (int i = 0; i < dots.size(); i++) {
            boolean on = i < entry.length();
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(on ? PrivateSpace.Ui.ACCENT : Color.TRANSPARENT);
            g.setStroke(dp(2), on ? PrivateSpace.Ui.ACCENT : PrivateSpace.Ui.sub(this));
            dots.get(i).setBackground(g);
        }
    }

    private void showError(String m) { err.setText(m); }

    private void setBusy(boolean on) {
        busy = on;
        progress.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
    }

    private void tap(String d) {
        if (busy || entry.length() >= PIN_LEN) return;
        entry.append(d);
        err.setText("");
        updateDots();
        if (entry.length() == PIN_LEN) submit(entry.toString());
    }

    private void back() {
        if (busy || entry.length() == 0) return;
        entry.setLength(entry.length() - 1);
        updateDots();
    }

    private void submit(final String value) {
        if (value.length() < 6) {
            showError("Use at least 6 characters");
            return;
        }
        if (!vault.isSetup()) {
            if (first == null) {
                first = value;
                entry.setLength(0);
                pwField.setText("");
                refreshTexts();
                updateDots();
                return;
            }
            if (!value.equals(first)) {
                first = null;
                entry.setLength(0);
                pwField.setText("");
                showError("Codes did not match. Start again.");
                refreshTexts();
                updateDots();
                return;
            }
        }
        setBusy(true);
        new Thread(new Runnable() {
            @Override public void run() {
                String msg = null;
                try {
                    if (!vault.isSetup()) vault.setup(value.toCharArray());
                    else vault.unlockWithPin(value.toCharArray());
                } catch (PrivateSpace.BadPinException e) {
                    msg = e.attemptsLeft > 0
                            ? "Wrong code. " + e.attemptsLeft + " tries left before a delay."
                            : "Wrong code.";
                } catch (PrivateSpace.LockedOutException e) {
                    long s = Math.max(1L, (e.untilMs - System.currentTimeMillis()) / 1000L);
                    msg = "Too many tries. Wait " + s + "s.";
                } catch (Exception e) {
                    msg = e.getMessage() != null ? e.getMessage() : "Something went wrong";
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (m == null) {
                            proceed();
                        } else {
                            setBusy(false);
                            entry.setLength(0);
                            pwField.setText("");
                            updateDots();
                            showError(m);
                        }
                    }
                });
            }
        }).start();
    }

    private void bio() {
        if (!vault.isSetup() || !vault.biometricEnabled() || busy) return;
        final Cipher cipher;
        try {
            cipher = vault.bioUnlockCipher();
        } catch (KeyPermanentlyInvalidatedException e) {
            vault.disableBiometric();
            showError("Fingerprints changed. Use your PIN.");
            return;
        } catch (Exception e) {
            return;
        }
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Private Space")
                .setNegativeButtonText("Use PIN")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build();
        new BiometricPrompt(this, ContextCompat.getMainExecutor(this), new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                BiometricPrompt.CryptoObject co = r.getCryptoObject();
                if (co == null || co.getCipher() == null) return;
                try {
                    vault.finishBioUnlock(co.getCipher());
                    proceed();
                } catch (Exception e) {
                    showError("Fingerprint failed. Use your PIN.");
                }
            }
        }).authenticate(info, new BiometricPrompt.CryptoObject(cipher));
    }
}
