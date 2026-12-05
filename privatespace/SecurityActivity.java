package net.typeblog.shelter.ps;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

import javax.crypto.Cipher;

public class SecurityActivity extends FragmentActivity {
    private PrivateSpace.Vault vault;
    private LinearLayout list;

    private int dp(int v) { return PrivateSpace.Ui.dp(this, v); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        PrivateSpace.Ui.style(this);
        vault = PrivateSpace.vault(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(48), dp(16), dp(24));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(PrivateSpace.Ui.bg(this));
        sv.addView(list);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private boolean bioAvailable() {
        return BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private LinearLayout textBlock(String t, String s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView a = new TextView(this);
        a.setText(t);
        a.setTextSize(16f);
        a.setTextColor(PrivateSpace.Ui.fg(this));
        box.addView(a);
        if (s.length() > 0) {
            TextView c = new TextView(this);
            c.setText(s);
            c.setTextSize(13f);
            c.setTextColor(PrivateSpace.Ui.sub(this));
            box.addView(c);
        }
        return box;
    }

    private GradientDrawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(14));
        g.setColor(PrivateSpace.Ui.card(this));
        return g;
    }

    private View row(String t, String s, final Runnable onClick) {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(dp(18), dp(16), dp(18), dp(16));
        r.setBackground(cardBg());
        r.setClickable(true);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onClick.run(); }
        });
        r.addView(textBlock(t, s));
        return r;
    }

    private View gap() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(10)));
        return v;
    }

    private void render() {
        list.removeAllViews();
        TextView head = new TextView(this);
        head.setText("Security");
        head.setTextSize(28f);
        head.setTextColor(PrivateSpace.Ui.fg(this));
        head.setPadding(dp(4), 0, 0, dp(18));
        list.addView(head);

        LinearLayout fp = new LinearLayout(this);
        fp.setGravity(Gravity.CENTER_VERTICAL);
        fp.setPadding(dp(18), dp(16), dp(18), dp(16));
        fp.setBackground(cardBg());
        fp.addView(textBlock("Fingerprint unlock",
                bioAvailable() ? "Hardware-backed key" : "Add a fingerprint in phone settings first"),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(vault.biometricEnabled());
        sw.setEnabled(bioAvailable());
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                if (on == vault.biometricEnabled()) return;
                if (on) {
                    enableBio();
                } else {
                    vault.disableBiometric();
                    render();
                }
            }
        });
        fp.addView(sw);
        list.addView(fp);
        list.addView(gap());

        final String[] labels = {"Immediately", "15 seconds", "30 seconds", "1 minute", "5 minutes"};
        final long[] values = {0L, 15000L, 30000L, 60000L, 300000L};
        int found = 2;
        for (int i = 0; i < values.length; i++) if (values[i] == vault.autoLockMs()) found = i;
        final int cur = found;
        list.addView(row("Auto-lock", labels[cur], new Runnable() {
            @Override public void run() {
                new AlertDialog.Builder(SecurityActivity.this)
                        .setTitle("Auto-lock after leaving the app")
                        .setSingleChoiceItems(labels, cur, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                vault.setAutoLockMs(values[which]);
                                d.dismiss();
                                render();
                            }
                        }).show();
            }
        }));
        list.addView(gap());

        list.addView(row("Change PIN / password", "", new Runnable() {
            @Override public void run() { changePin(); }
        }));
        list.addView(gap());
        list.addView(row("Lock now", "", new Runnable() {
            @Override public void run() {
                vault.lock();
                finish();
            }
        }));
    }

    private void enableBio() {
        try {
            Cipher c = vault.bioEnableCipher();
            BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Enable fingerprint unlock")
                    .setNegativeButtonText("Cancel")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .build();
            new BiometricPrompt(this, ContextCompat.getMainExecutor(this), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                    BiometricPrompt.CryptoObject co = r.getCryptoObject();
                    if (co != null && co.getCipher() != null) {
                        try {
                            vault.finishBioEnable(co.getCipher());
                        } catch (Exception e) {
                            toast("Could not enable fingerprint");
                        }
                    }
                    render();
                }

                @Override
                public void onAuthenticationError(int code, CharSequence msg) {
                    render();
                }
            }).authenticate(info, new BiometricPrompt.CryptoObject(c));
        } catch (Exception e) {
            toast("Could not enable fingerprint");
            render();
        }
    }

    private void changePin() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText oldF = new EditText(this);
        oldF.setHint("Current");
        oldF.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText newF = new EditText(this);
        newF.setHint("New (6+ characters)");
        newF.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(oldF);
        box.addView(newF);
        new AlertDialog.Builder(this).setTitle("Change PIN / password").setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Change", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final String o = oldF.getText().toString();
                        final String n = newF.getText().toString();
                        new Thread(new Runnable() {
                            @Override public void run() {
                                String res;
                                try {
                                    vault.changePin(o.toCharArray(), n.toCharArray());
                                    res = "PIN changed";
                                } catch (PrivateSpace.BadPinException e) {
                                    res = "Current PIN was wrong";
                                } catch (PrivateSpace.LockedOutException e) {
                                    res = "Too many tries. Wait a moment.";
                                } catch (Exception e) {
                                    res = e.getMessage() != null ? e.getMessage() : "Failed";
                                }
                                final String msg = res;
                                runOnUiThread(new Runnable() {
                                    @Override public void run() { toast(msg); }
                                });
                            }
                        }).start();
                    }
                }).show();
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }
}
