package com.codyedwin.hubvault.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.data.TransferRecord;

import java.util.ArrayList;
import java.util.List;

/** RecyclerView adapter for the transfer queue and history rows. */
public final class TransferAdapter extends RecyclerView.Adapter<TransferAdapter.Holder> {
    public interface Callbacks {
        void onPause(TransferRecord record);

        void onResume(TransferRecord record);

        void onCancel(TransferRecord record);

        void onRemove(TransferRecord record);
    }

    private final List<TransferRecord> items = new ArrayList<>();
    private final Callbacks callbacks;

    public TransferAdapter(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public void submit(List<TransferRecord> records) {
        items.clear();
        if (records != null) {
            items.addAll(records);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.transfer_row, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        TransferRecord r = items.get(position);
        Context context = h.itemView.getContext();
        boolean upload = r.direction == TransferRecord.Direction.UPLOAD;
        h.icon.setImageResource(upload ? R.drawable.ic_extract : R.drawable.ic_save);
        h.name.setText(r.name);
        String meta = (upload ? "Upload" : "Download")
                + " \u00b7 " + Format.bytes(r.size) + " \u00b7 " + r.chunkCount + " chunks"
                + " \u00b7 " + ChunkSize.label(r.chunkSize <= 0 ? ChunkSize.DEFAULT : r.chunkSize)
                + (r.encrypted ? " \u00b7 encrypted" : "")
                + (r.folderPath != null && !r.folderPath.isEmpty()
                ? " \u00b7 " + r.folderPath : "");
        h.meta.setText(meta);
        h.status.setText(Format.statusLabel(context, r.status));
        h.status.setTextColor(Format.statusColor(context, r.status));
        int percent = r.status == TransferRecord.Status.COMPLETED ? 100 : r.percent();
        h.progress.setProgress(percent);
        h.progress.setVisibility(View.VISIBLE);

        String detail;
        switch (r.status) {
            case COMPLETED:
                detail = upload ? "Uploaded and committed to GitHub."
                        : "Downloaded and verified (chunks + whole-file SHA-256).";
                break;
            case FAILED:
            case INTERRUPTED:
                detail = r.error == null || r.error.isEmpty()
                        ? "Transfer did not finish. Tap Retry." : r.error;
                break;
            case PAUSED:
                detail = "Paused at " + percent + "%. Uploaded chunks are kept for resume.";
                break;
            case QUEUED:
                detail = "Waiting in the queue\u2026";
                break;
            default:
                detail = percent + "% \u00b7 " + Format.bytes(r.progressBytes) + " of "
                        + Format.bytes(r.totalBytes);
                break;
        }
        h.detail.setText(detail);

        boolean runningOrQueued = r.status == TransferRecord.Status.RUNNING
                || r.status == TransferRecord.Status.QUEUED;
        boolean paused = r.status == TransferRecord.Status.PAUSED;
        boolean retryable = r.status == TransferRecord.Status.FAILED
                || r.status == TransferRecord.Status.INTERRUPTED;
        boolean completed = r.status == TransferRecord.Status.COMPLETED;

        h.btnPause.setVisibility(runningOrQueued ? View.VISIBLE : View.GONE);
        h.btnResume.setVisibility(paused || retryable ? View.VISIBLE : View.GONE);
        h.btnResume.setText(paused ? R.string.transfers_resume : R.string.transfers_retry);
        h.btnCancel.setVisibility(runningOrQueued || paused ? View.VISIBLE : View.GONE);
        h.btnRemove.setVisibility(retryable || completed ? View.VISIBLE : View.GONE);

        h.btnPause.setOnClickListener(v -> callbacks.onPause(r));
        h.btnResume.setOnClickListener(v -> callbacks.onResume(r));
        h.btnCancel.setOnClickListener(v -> callbacks.onCancel(r));
        h.btnRemove.setOnClickListener(v -> callbacks.onRemove(r));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView meta;
        final TextView status;
        final ProgressBar progress;
        final TextView detail;
        final Button btnPause;
        final Button btnResume;
        final Button btnCancel;
        final Button btnRemove;

        Holder(View v) {
            super(v);
            icon = v.findViewById(R.id.tr_icon);
            name = v.findViewById(R.id.tr_name);
            meta = v.findViewById(R.id.tr_meta);
            status = v.findViewById(R.id.tr_status);
            progress = v.findViewById(R.id.tr_progress);
            detail = v.findViewById(R.id.tr_detail);
            btnPause = v.findViewById(R.id.tr_btn_pause);
            btnResume = v.findViewById(R.id.tr_btn_resume);
            btnCancel = v.findViewById(R.id.tr_btn_cancel);
            btnRemove = v.findViewById(R.id.tr_btn_remove);
        }
    }
}
