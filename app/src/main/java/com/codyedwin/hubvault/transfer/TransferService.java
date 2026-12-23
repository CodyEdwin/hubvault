package com.codyedwin.hubvault.transfer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import com.codyedwin.hubvault.HubVaultApp;
import com.codyedwin.hubvault.MainActivity;
import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.data.TransferRecord;

/**
 * Foreground data-sync service that keeps the transfer queue alive while the
 * app is backgrounded. Progress is shown in an ongoing notification with
 * Pause and Cancel actions; the actual queue processing lives in
 * {@link TransferCoordinator} and state is durable in SQLite.
 */
public final class TransferService extends Service {
    public static final String ACTION_KICK = "com.codyedwin.hubvault.action.KICK";
    private static final String CHANNEL_ID = "hubvault_transfers";
    private static final int NOTIFICATION_ID = 0x4856;

    private TransferCoordinator coordinator;
    private boolean foregroundStarted;
    private final TransferCoordinator.Listener listener = this::onCoordinatorChanged;

    public static void start(Context context) {
        Intent intent = new Intent(context, TransferService.class).setAction(ACTION_KICK);
        context.getApplicationContext().startForegroundService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        coordinator = HubVaultApp.graphFrom(this).coordinator();
        createChannel();
        coordinator.addListener(listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foregroundStarted) {
            startForeground(NOTIFICATION_ID, buildNotification(coordinator.currentProgress()));
            foregroundStarted = true;
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(coordinator.currentProgress()));
            }
        }
        coordinator.kick();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (coordinator != null) {
            coordinator.removeListener(listener);
        }
        foregroundStarted = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void onCoordinatorChanged() {
        if (!foregroundStarted) {
            return;
        }
        TransferCoordinator.ActiveProgress progress = coordinator.currentProgress();
        if (progress == null && !coordinator.hasPendingWork()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(progress));
        }
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "File transfers", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Upload and download progress for HubVault transfers");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification(TransferCoordinator.ActiveProgress progress) {
        String title;
        String text;
        int percent = 0;
        boolean indeterminate = progress == null;
        if (progress == null) {
            title = "HubVault transfer";
            text = "Preparing transfer queue\u2026";
        } else {
            boolean upload = progress.direction == TransferRecord.Direction.UPLOAD;
            title = (upload ? "Uploading " : "Downloading ") + progress.name;
            percent = progress.percent();
            StringBuilder sb = new StringBuilder();
            sb.append(progress.stage == null ? (upload ? "Uploading" : "Downloading")
                    : progress.stage);
            sb.append(" \u00b7 ").append(percent).append("%");
            if (progress.chunkCount > 0) {
                int shown = Math.max(1, Math.min(progress.chunkIndex, progress.chunkCount));
                sb.append(" \u00b7 chunk ").append(shown).append("/").append(progress.chunkCount);
            }
            text = sb.toString();
        }
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_TRANSFERS, true);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_operation)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(100, percent, false);
        }
        if (progress != null && progress.transferId > 0) {
            long id = progress.transferId;
            Intent pause = new Intent(this, TransferActionReceiver.class)
                    .setAction(TransferActionReceiver.ACTION_PAUSE)
                    .putExtra(TransferActionReceiver.EXTRA_ID, id);
            PendingIntent pausePi = PendingIntent.getBroadcast(this, (int) (id * 10 + 1), pause,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_media_pause, "Pause", pausePi);
            Intent cancel = new Intent(this, TransferActionReceiver.class)
                    .setAction(TransferActionReceiver.ACTION_CANCEL)
                    .putExtra(TransferActionReceiver.EXTRA_ID, id);
            PendingIntent cancelPi = PendingIntent.getBroadcast(this, (int) (id * 10 + 2), cancel,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi);
        }
        return b.build();
    }
}
