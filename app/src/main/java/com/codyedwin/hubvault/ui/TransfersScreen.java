package com.codyedwin.hubvault.ui;

import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.data.TransferRecord;
import com.codyedwin.hubvault.transfer.TransferCoordinator;

import java.util.List;

/** Transfer queue and history screen backed by SQLite and the foreground coordinator. */
public final class TransfersScreen extends BaseScreen implements TransferAdapter.Callbacks {
    private RecyclerView list;
    private TextView summary;
    private Button clearCompleted;
    private View empty;
    private TransferAdapter adapter;
    private final TransferCoordinator.Listener coordinatorListener = this::refresh;

    public TransfersScreen(ScreenHost host) {
        super(host);
    }

    @Override
    public int bottomTab() {
        return 1;
    }

    @Override
    protected View build(LayoutInflater inflater, ViewGroup parent) {
        View v = inflater.inflate(R.layout.screen_transfers, parent, false);
        list = v.findViewById(R.id.transfer_list);
        summary = v.findViewById(R.id.transfers_summary);
        clearCompleted = v.findViewById(R.id.btn_clear_completed);
        empty = v.findViewById(R.id.transfers_empty);
        list.setLayoutManager(new LinearLayoutManager(host.context()));
        adapter = new TransferAdapter(this);
        list.setAdapter(adapter);
        host.setTopBar(host.context().getString(R.string.title_transfers),
                host.context().getString(R.string.subtitle_transfers), false, 0, null);
        clearCompleted.setOnClickListener(x -> {
            if (graph.coordinator().listTransfers().isEmpty()) {
                return;
            }
            host.confirm(host.context().getString(R.string.transfers_clear_completed_title),
                    host.context().getString(R.string.transfers_clear_completed_body), () -> {
                        graph.coordinator().clearCompleted();
                        refresh();
                    });
        });
        return v;
    }

    @Override
    public void onResume() {
        graph.coordinator().addListener(coordinatorListener);
        refresh();
    }

    @Override
    public void onDestroy() {
        graph.coordinator().removeListener(coordinatorListener);
    }

    private void refresh() {
        if (list == null) {
            return;
        }
        List<TransferRecord> records = graph.coordinator().listTransfers();
        adapter.submit(records);
        int active = 0;
        int completed = 0;
        for (TransferRecord r : records) {
            if (r.status == TransferRecord.Status.COMPLETED) {
                completed++;
            } else if (r.status == TransferRecord.Status.RUNNING
                    || r.status == TransferRecord.Status.QUEUED
                    || r.status == TransferRecord.Status.PAUSED) {
                active++;
            }
        }
        boolean isEmpty = records.isEmpty();
        empty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        list.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        if (isEmpty) {
            summary.setText("No transfers yet");
        } else {
            summary.setText(active + " active \u00b7 " + completed + " completed \u00b7 "
                    + records.size() + " total");
        }
        clearCompleted.setVisibility(completed > 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onPause(TransferRecord record) {
        graph.coordinator().pause(record.id);
    }

    @Override
    public void onResume(TransferRecord record) {
        host.resumeTransfer(record.id);
    }

    @Override
    public void onCancel(TransferRecord record) {
        graph.coordinator().cancel(record.id);
    }

    @Override
    public void onRemove(TransferRecord record) {
        graph.coordinator().cancel(record.id);
    }
}
