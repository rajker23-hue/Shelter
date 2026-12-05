package net.typeblog.shelter.ps;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Private Space layer: PIN / fingerprint lock, encryption keys, auto-lock guard. */
public final class PrivateSpace {
    private PrivateSpace() {}

    public static class BadPinException extends RuntimeException {
        public final int attemptsLeft;
        public BadPinException(int attemptsLeft) { super("bad pin"); this.attemptsLeft = attemptsLeft; }
    }

    public static class LockedOutException extends RuntimeException {
        public final long untilMs;
        public LockedOutException(long untilMs) { super("locked out"); this.untilMs = untilMs; }
    }

    // ------------------------------------------------------------ crypto

    static final class Crypto {
        private static final SecureRandom RNG = new SecureRandom();

        static byte[] random(int n) {
            byte[] b = new byte[n];
            RNG.nextBytes(b);
            return b;
        }

        static byte[] derive(char[] pin, byte[] salt, int iterations, String alg) throws Exception {
            PBEKeySpec spec = new PBEKeySpec(pin, salt, iterations, 256);
            try {
                return SecretKeyFactory.getInstance(alg).generateSecret(spec).getEncoded();
            } finally {
                spec.clearPassword();
            }
        }

        /** Returns IV || ciphertext+tag. */
        static byte[] seal(byte[] key, byte[] plain, byte[] aad) throws Exception {
            byte[] iv = random(12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(aad);
            byte[] ct = c.doFinal(plain);
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return out;
        }

        /** Throws AEADBadTagException if the key is wrong or the data was tampered with. */
        static byte[] open(byte[] key, byte[] blob, byte[] aad) throws Exception {
            byte[] iv = Arrays.copyOfRange(blob, 0, 12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(aad);
            return c.doFinal(blob, 12, blob.length - 12);
        }
    }

    // ------------------------------------------------------------ vault

    /**
     * masterKey (random 256-bit, never stored in clear)
     *   - wrapped by a PIN-derived key (PBKDF2)                      -> PIN unlock
     *   - wrapped by an Android Keystore key needing a biometric     -> fingerprint unlock
     */
    public static final class Vault {
        private static final String AAD = "pin-wrap-v1";
        private static final String KS_ALIAS = "private_space_bio_key";
        private final SharedPreferences prefs;
        private volatile byte[] master;
        private long backgroundedAt;

        Vault(Context c) {
            prefs = c.getSharedPreferences("private_space_vault", Context.MODE_PRIVATE);
        }

        private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.NO_WRAP); }
        private static byte[] unb64(String s) { return Base64.decode(s, Base64.NO_WRAP); }

        public boolean isSetup() { return prefs.contains("pin_wrapped"); }
        public boolean isUnlocked() { return master != null; }
        public boolean biometricEnabled() { return prefs.contains("bio_wrapped"); }
        public long autoLockMs() { return prefs.getLong("auto_lock_ms", 30000L); }
        public void setAutoLockMs(long v) { prefs.edit().putLong("auto_lock_ms", v).apply(); }

        private byte[] requireMaster() {
            byte[] m = master;
            if (m == null) throw new IllegalStateException("vault locked");
            return m;
        }

        // ---- PIN ----
        public void setup(char[] pin) {
            if (isSetup()) throw new IllegalStateException("already set up");
            if (pin.length < 6) throw new IllegalArgumentException("PIN must be at least 6 characters");
            byte[] m = Crypto.random(32);
            storePinWrap(m, pin);
            master = m;
        }

        private void storePinWrap(byte[] m, char[] pin) {
            byte[] k = null;
            try {
                byte[] salt = Crypto.random(16);
                int iters = 210000;
                String alg = Build.VERSION.SDK_INT >= 26 ? "PBKDF2WithHmacSHA256" : "PBKDF2WithHmacSHA1";
                k = Crypto.derive(pin, salt, iters, alg);
                byte[] wrapped = Crypto.seal(k, m, AAD.getBytes());
                prefs.edit().putString("pin_salt", b64(salt)).putInt("pin_iters", iters)
                        .putString("pin_alg", alg).putString("pin_wrapped", b64(wrapped)).apply();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                if (k != null) Arrays.fill(k, (byte) 0);
            }
        }

        public void unlockWithPin(char[] pin) {
            long now = System.currentTimeMillis();
            long until = prefs.getLong("lock_until", 0L);
            if (until > now) throw new LockedOutException(until);
            byte[] k = null;
            try {
                k = Crypto.derive(pin, unb64(prefs.getString("pin_salt", "")),
                        prefs.getInt("pin_iters", 210000),
                        prefs.getString("pin_alg", "PBKDF2WithHmacSHA256"));
                master = Crypto.open(k, unb64(prefs.getString("pin_wrapped", "")), AAD.getBytes());
                prefs.edit().putInt("fails", 0).putLong("lock_until", 0L).apply();
            } catch (AEADBadTagException e) {
                int fails = prefs.getInt("fails", 0) + 1;
                SharedPreferences.Editor ed = prefs.edit().putInt("fails", fails);
                if (fails >= 5) {
                    long delay = Math.min(30000L << Math.min(fails - 5, 7), 3600000L);
                    ed.putLong("lock_until", now + delay);
                }
                ed.apply();
                throw new BadPinException(Math.max(0, 5 - fails));
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                if (k != null) Arrays.fill(k, (byte) 0);
            }
        }

        public void changePin(char[] oldPin, char[] newPin) {
            if (newPin.length < 6) throw new IllegalArgumentException("PIN must be at least 6 characters");
            lock();
            unlockWithPin(oldPin);
            storePinWrap(requireMaster(), newPin);
        }

        // ---- biometric ----
        @SuppressWarnings("deprecation")
        private SecretKey bioKey(boolean create) throws Exception {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (create) {
                ks.deleteEntry(KS_ALIAS);
                KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(KS_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setUserAuthenticationRequired(true)
                        .setInvalidatedByBiometricEnrollment(true);
                if (Build.VERSION.SDK_INT >= 30) {
                    b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
                } else {
                    b.setUserAuthenticationValidityDurationSeconds(-1);
                }
                KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                kg.init(b.build());
                kg.generateKey();
            }
            return (SecretKey) ks.getKey(KS_ALIAS, null);
        }

        /** Step 1 of enabling fingerprint: cipher for BiometricPrompt. Vault must be unlocked. */
        public Cipher bioEnableCipher() throws Exception {
            requireMaster();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, bioKey(true));
            return c;
        }

        public void finishBioEnable(Cipher c) throws Exception {
            byte[] wrapped = c.doFinal(requireMaster());
            prefs.edit().putString("bio_iv", b64(c.getIV())).putString("bio_wrapped", b64(wrapped)).apply();
        }

        /** Throws KeyPermanentlyInvalidatedException if fingerprints changed. */
        public Cipher bioUnlockCipher() throws Exception {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey key = bioKey(false);
            if (key == null) throw new IllegalStateException("no key");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, unb64(prefs.getString("bio_iv", ""))));
            return c;
        }

        public void finishBioUnlock(Cipher c) throws Exception {
            master = c.doFinal(unb64(prefs.getString("bio_wrapped", "")));
        }

        public void disableBiometric() {
            prefs.edit().remove("bio_iv").remove("bio_wrapped").apply();
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                ks.deleteEntry(KS_ALIAS);
            } catch (Exception ignored) {
            }
        }

        // ---- locking ----
        public void lock() {
            byte[] m = master;
            if (m != null) Arrays.fill(m, (byte) 0);
            master = null;
        }

        void onBackground() { backgroundedAt = System.currentTimeMillis(); }

        void onForeground() {
            if (isUnlocked() && System.currentTimeMillis() - backgroundedAt >= autoLockMs()) lock();
        }
    }

    private static Vault instance;

    public static synchronized Vault vault(Context c) {
        if (instance == null) instance = new Vault(c.getApplicationContext());
        return instance;
    }

    // ------------------------------------------------------------ look

    public static final class Ui {
        static final int ACCENT = 0xFF3E7BFF;
        static final int ERROR = 0xFFE5484D;

        static boolean dark(Context c) {
            return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        }
        static int bg(Context c) { return dark(c) ? 0xFF101114 : 0xFFF6F7F9; }
        static int fg(Context c) { return dark(c) ? 0xFFF2F3F5 : 0xFF15171A; }
        static int sub(Context c) { return dark(c) ? 0xFF9AA0A6 : 0xFF5F6368; }
        static int card(Context c) { return dark(c) ? 0xFF1B1D22 : 0xFFFFFFFF; }
        static int dp(Context c, int v) {
            return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
        }

        /** Matches status/navigation bars to the screen and fixes icon contrast in light mode. */
        static void style(Activity a) {
            a.getWindow().setStatusBarColor(bg(a));
            a.getWindow().setNavigationBarColor(bg(a));
            if (!dark(a) && Build.VERSION.SDK_INT >= 23) {
                int f = a.getWindow().getDecorView().getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                a.getWindow().getDecorView().setSystemUiVisibility(f);
            }
        }
    }

    // ------------------------------------------------------------ guard

    /**
     * Installed at process start by GuardProvider. Blocks screenshots, locks when the screen
     * turns off or the app stays in the background past the auto-lock time, and shows the
     * lock screen whenever the vault is locked.
     */
    public static final class Guard implements Application.ActivityLifecycleCallbacks {
        static volatile boolean lockShowing = false;
        private static boolean installed = false;
        private static final Guard INSTANCE = new Guard();
        private int started = 0;

        public static synchronized void install(final Application app) {
            if (installed) return;
            installed = true;
            app.registerActivityLifecycleCallbacks(INSTANCE);
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { vault(app).lock(); }
            }, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        }

        @Override public void onActivityCreated(Activity a, Bundle s) {
            a.getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE);
        }

        @Override public void onActivityStarted(Activity a) {
            Vault v = vault(a);
            if (started == 0) v.onForeground();
            started++;
            if (a instanceof LockActivity) return;
            if (!v.isUnlocked() && !lockShowing) {
                lockShowing = true;
                a.startActivity(new Intent(a, LockActivity.class).putExtra("relock", true));
            }
        }

        @Override public void onActivityStopped(Activity a) {
            started--;
            if (started <= 0) {
                started = 0;
                vault(a).onBackground();
            }
        }

        @Override public void onActivityResumed(final Activity a) {
            if (!a.getClass().getName().equals(LauncherTarget.NAME)) return;
            View decor = a.getWindow().getDecorView();
            if (decor.findViewWithTag("ps_btn") != null) return;
            ImageView btn = new ImageView(a);
            btn.setTag("ps_btn");
            btn.setImageResource(android.R.drawable.ic_lock_idle_lock);
            btn.setColorFilter(Color.WHITE);
            int pad = Ui.dp(a, 10);
            btn.setPadding(pad, pad, pad, pad);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Ui.ACCENT);
            btn.setBackground(bg);
            btn.setElevation(Ui.dp(a, 6));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    a.startActivity(new Intent(a, SecurityActivity.class));
                }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(a, 44), Ui.dp(a, 44),
                    Gravity.BOTTOM | Gravity.START);
            lp.setMargins(Ui.dp(a, 16), 0, 0, Ui.dp(a, 24));
            a.addContentView(btn, lp);
        }

        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle o) {}
        @Override public void onActivityDestroyed(Activity a) {}
    }
}
