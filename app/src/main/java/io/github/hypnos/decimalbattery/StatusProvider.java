package io.github.hypnos.decimalbattery;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/** Reliable explicit status channel from the hooked SystemUI process to the module app. */
public final class StatusProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle result = new Bundle();
        if (!StatusContract.PROVIDER_METHOD_PUBLISH.equals(method) || extras == null) {
            result.putBoolean("accepted", false);
            return result;
        }
        String sourcePackage = extras.getString(StatusContract.EXTRA_PACKAGE, "");
        if (!"com.android.systemui".equals(sourcePackage)) {
            result.putBoolean("accepted", false);
            return result;
        }
        try {
            DiagnosticStore.saveStatus(providerContext(), extras);
            result.putBoolean("accepted", true);
        } catch (Throwable error) {
            result.putBoolean("accepted", false);
            result.putString("error", error.getClass().getSimpleName());
        }
        return result;
    }

    private android.content.Context providerContext() {
        android.content.Context context = getContext();
        if (context == null) throw new IllegalStateException("Provider context unavailable");
        return context;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
