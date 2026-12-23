package com.codyedwin.hubvault.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;

import androidx.core.content.ContextCompat;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.data.TransferRecord;

import java.text.DateFormat;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;

/** Formatting and icon/tint helpers for the UI. */
public final class Format {
    private Format() {}

    public static String bytes(long value) {
        if (value < 0) {
            return "—";
        }
        if (value < 1024) {
            return value + " B";
        }
        double v = value / 1024.0;
        if (v < 1024) {
            return String.format(Locale.US, "%.1f KB", v);
        }
        v /= 1024.0;
        if (v < 1024) {
            return String.format(Locale.US, "%.1f MB", v);
        }
        v /= 1024.0;
        return String.format(Locale.US, "%.2f GB", v);
    }

    public static String date(String isoInstant) {
        if (TextUtils.isEmpty(isoInstant)) {
            return "—";
        }
        try {
            Date d = Date.from(Instant.parse(isoInstant));
            return DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(d);
        } catch (RuntimeException e) {
            return isoInstant;
        }
    }

    private static String lowerName(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    public static int fileIcon(String mime, String name) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String n = lowerName(name);
        if (m.startsWith("image/") || ends(n, ".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic", ".bmp")) {
            return R.drawable.ic_image;
        }
        if (m.startsWith("video/") || ends(n, ".mp4", ".mkv", ".mov", ".webm", ".avi")) {
            return R.drawable.ic_video;
        }
        if (m.startsWith("audio/") || ends(n, ".mp3", ".m4a", ".ogg", ".flac", ".wav", ".opus")) {
            return R.drawable.ic_audio;
        }
        if (m.contains("pdf") || ends(n, ".pdf")) {
            return R.drawable.ic_pdf;
        }
        if (m.contains("zip") || m.contains("tar") || m.contains("gzip") || m.contains("rar")
                || m.contains("7z") || m.contains("compressed")
                || ends(n, ".zip", ".tar", ".gz", ".tgz", ".rar", ".7z", ".xz")) {
            return R.drawable.ic_archive;
        }
        if (m.contains("android.package") || m.contains("vnd.android.package")
                || ends(n, ".apk", ".apks", ".aab")) {
            return R.drawable.ic_apk;
        }
        if (m.startsWith("text/") || ends(n, ".txt", ".md", ".log", ".csv")) {
            return R.drawable.ic_text;
        }
        if (m.contains("json") || m.contains("xml") || m.contains("javascript")
                || ends(n, ".java", ".js", ".ts", ".py", ".c", ".cpp", ".h", ".go", ".rs",
                ".html", ".css", ".yaml", ".yml", ".json", ".xml")) {
            return R.drawable.ic_code;
        }
        return R.drawable.ic_file;
    }

    public static int fileTint(Context context, String mime, String name) {
        int icon = fileIcon(mime, name);
        int color;
        if (icon == R.drawable.ic_image) {
            color = R.color.tint_image;
        } else if (icon == R.drawable.ic_video) {
            color = R.color.tint_video;
        } else if (icon == R.drawable.ic_audio) {
            color = R.color.tint_audio;
        } else if (icon == R.drawable.ic_pdf) {
            color = R.color.tint_pdf;
        } else if (icon == R.drawable.ic_archive) {
            color = R.color.tint_archive;
        } else if (icon == R.drawable.ic_apk) {
            color = R.color.tint_apk;
        } else if (icon == R.drawable.ic_text) {
            color = R.color.tint_text;
        } else if (icon == R.drawable.ic_code) {
            color = R.color.tint_code;
        } else {
            color = R.color.tint_file;
        }
        return ContextCompat.getColor(context, color);
    }

    private static boolean ends(String text, String... suffixes) {
        for (String suffix : suffixes) {
            if (text.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    public static String statusLabel(Context context, TransferRecord.Status status) {
        switch (status) {
            case QUEUED:
                return context.getString(R.string.transfers_status_queued);
            case RUNNING:
                return context.getString(R.string.transfers_status_running);
            case PAUSED:
                return context.getString(R.string.transfers_status_paused);
            case FAILED:
                return context.getString(R.string.transfers_status_failed);
            case COMPLETED:
                return context.getString(R.string.transfers_status_completed);
            case INTERRUPTED:
            default:
                return context.getString(R.string.transfers_status_interrupted);
        }
    }

    public static ColorStateList statusColor(Context context, TransferRecord.Status status) {
        int color;
        switch (status) {
            case COMPLETED:
                color = R.color.green;
                break;
            case FAILED:
            case INTERRUPTED:
                color = R.color.red;
                break;
            case PAUSED:
                color = R.color.text_secondary;
                break;
            default:
                color = R.color.accent;
                break;
        }
        return ColorStateList.valueOf(ContextCompat.getColor(context, color));
    }
}
