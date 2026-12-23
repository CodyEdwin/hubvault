package com.codyedwin.hubvault;

import android.app.Application;

/**
 * Application entry point. The scaffold is intentionally empty; the service
 * locator (settings store, vault database, transfer coordinator) is wired up
 * by the build phase.
 */
public class HubVaultApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
    }
}
