package com.codyedwin.hubvault.ui;

import android.net.Uri;

/** One file selected through the Storage Access Framework. */
public final class UploadItem {
    public final Uri uri;
    public final String name;
    public final String mime;
    public final long size;

    public UploadItem(Uri uri, String name, String mime, long size) {
        this.uri = uri;
        this.name = name;
        this.mime = mime;
        this.size = size;
    }
}
