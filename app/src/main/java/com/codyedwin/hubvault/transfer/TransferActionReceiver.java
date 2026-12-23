package com.codyedwin.hubvault.transfer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.codyedwin.hubvault.HubVaultApp;

/** Handles Pause/Cancel notification actions for the active transfer. */
public final class TransferActionReceiver extends BroadcastReceiver {
    public static final String ACTION_PAUSE = "com.codyedwin.hubvault.action.PAUSE";
    public static final String ACTION_CANCEL = "com.codyedwin.hubvault.action.CANCEL";
    public static final String EXTRA_ID = "transfer_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        long id = intent.getLongExtra(EXTRA_ID, -1);
        if (id <= 0) {
            return;
        }
        TransferCoordinator coordinator = HubVaultApp.graphFrom(context).coordinator();
        String action = intent.getAction();
        if (ACTION_PAUSE.equals(action)) {
            coordinator.pause(id);
        } else if (ACTION_CANCEL.equals(action)) {
            coordinator.cancel(id);
        }
    }
}
