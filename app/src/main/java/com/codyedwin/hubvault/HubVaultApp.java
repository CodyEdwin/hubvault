package com.codyedwin.hubvault;

import android.app.Application;
import android.content.Context;

/** Application entry point exposing the single {@link AppGraph}. */
public final class HubVaultApp extends Application {
    private AppGraph graph;

    @Override
    public void onCreate() {
        super.onCreate();
        graph = new AppGraph(this);
    }

    public AppGraph graph() {
        return graph;
    }

    public static AppGraph graphFrom(Context context) {
        return ((HubVaultApp) context.getApplicationContext()).graph();
    }
}
