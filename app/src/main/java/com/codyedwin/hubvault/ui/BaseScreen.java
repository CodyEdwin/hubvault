package com.codyedwin.hubvault.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import com.codyedwin.hubvault.AppGraph;

/** Base for the single-activity screens (inflated views owned by MainActivity). */
public abstract class BaseScreen {
    protected final ScreenHost host;
    protected final AppGraph graph;
    protected View root;

    protected BaseScreen(ScreenHost host) {
        this.host = host;
        this.graph = host.graph();
    }

    public final View createView() {
        if (root == null) {
            root = build(LayoutInflater.from(host.context()), host.screenContainer());
        }
        return root;
    }

    protected abstract View build(LayoutInflater inflater, ViewGroup parent);

    public void onResume() {}

    public void onDestroy() {}

    /** Bottom navigation tab index (0 library, 1 transfers, 2 settings) or -1 to hide it. */
    public int bottomTab() {
        return -1;
    }
}
