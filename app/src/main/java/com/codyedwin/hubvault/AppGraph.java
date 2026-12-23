package com.codyedwin.hubvault;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.codyedwin.hubvault.data.SettingsStore;
import com.codyedwin.hubvault.data.VaultDatabase;
import com.codyedwin.hubvault.data.VaultRepository;
import com.codyedwin.hubvault.security.KeystoreSecretStore;
import com.codyedwin.hubvault.security.TokenStore;
import com.codyedwin.hubvault.transfer.TransferCoordinator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application-scoped object graph. Holds the settings, database, Keystore
 * wrappers, repository, transfer coordinator and a small background executor
 * for non-transfer UI work (validation, refresh, verify, delete).
 */
public final class AppGraph {
    private final SettingsStore settings;
    private final VaultDatabase database;
    private final KeystoreSecretStore secretStore;
    private final TokenStore tokenStore;
    private final VaultRepository repository;
    private final TransferCoordinator coordinator;
    private final ExecutorService ioExecutor;
    private final Handler mainHandler;

    public AppGraph(Context context) {
        Context app = context.getApplicationContext();
        this.settings = new SettingsStore(app);
        this.database = new VaultDatabase(app);
        this.secretStore = new KeystoreSecretStore(app);
        this.tokenStore = new TokenStore(secretStore);
        this.repository = new VaultRepository(database, tokenStore, settings);
        this.coordinator = new TransferCoordinator(app, database, repository);
        this.coordinator.recoverInterrupted();
        this.ioExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "hubvault-io");
            t.setDaemon(true);
            return t;
        });
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public SettingsStore settings() {
        return settings;
    }

    public VaultDatabase database() {
        return database;
    }

    public TokenStore tokenStore() {
        return tokenStore;
    }

    public VaultRepository repository() {
        return repository;
    }

    public TransferCoordinator coordinator() {
        return coordinator;
    }

    public ExecutorService io() {
        return ioExecutor;
    }

    public Handler main() {
        return mainHandler;
    }

    /** Runs {@code work} off the main thread and {@code onMain} (if non-null) on the main thread. */
    public void runIo(Runnable work, Runnable onMain) {
        ioExecutor.execute(() -> {
            try {
                work.run();
            } finally {
                if (onMain != null) {
                    mainHandler.post(onMain);
                }
            }
        });
    }

    public void post(Runnable r) {
        mainHandler.post(r);
    }
}
