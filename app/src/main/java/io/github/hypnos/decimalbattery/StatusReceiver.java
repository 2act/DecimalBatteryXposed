package io.github.hypnos.decimalbattery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Receives explicit, package-scoped heartbeat broadcasts from the hooked SystemUI process. */
public final class StatusReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "DecimalBattery-StatusStore");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !StatusContract.ACTION_STATUS.equals(intent.getAction())) return;
        String sourcePackage = intent.getStringExtra(StatusContract.EXTRA_PACKAGE);
        if (!"com.android.systemui".equals(sourcePackage)) return;
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                DiagnosticStore.saveStatus(app, intent);
            } finally {
                result.finish();
            }
        });
    }
}
