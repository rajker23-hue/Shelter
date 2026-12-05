package net.typeblog.shelter.ps;

import android.app.Application;
import android.app.admin.DevicePolicyManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

/** Runs at process start so the guard is active even when Android restores the app directly. */
public class GuardProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        Context c = getContext();
        if (c == null) return true;
        // The copy of this app that lives inside the work profile must not get a lock screen.
        DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm != null && dpm.isProfileOwnerApp(c.getPackageName())) return true;
        Context app = c.getApplicationContext();
        if (app instanceof Application) PrivateSpace.Guard.install((Application) app);
        return true;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
