package com.codyedwin.hubvault.ui;

import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.chunk.Sha256;
import com.codyedwin.hubvault.core.manifest.EncryptionSpec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.TransferListener;
import com.codyedwin.hubvault.core.vault.VerificationReport;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.TransferRecord;

import java.util.List;
import java.util.Locale;

/** Item detail: metadata, download, verify, copy path and atomic delete. */
public final class ItemDetailScreen extends BaseScreen {
    private final String fileId;
    private SavedVault vault;
    private VaultItem item;
    private boolean busy;
    private long shownTransferId = -1;

    private TextView nameView;
    private TextView badgeView;
    private TextView sizeLine;
    private ImageView iconView;
    private LinearLayout metaContainer;
    private View progressBox;
    private TextView progressText;
    private ProgressBar progressBar;
    private TextView status;
    private Button btnDownload;
    private Button btnVerify;
    private Button btnCopy;
    private Button btnDelete;

    private final TransferCoordinatorListener coordinatorListener = new TransferCoordinatorListener();

    public ItemDetailScreen(ScreenHost host, String fileId) {
        super(host);
        this.fileId = fileId;
    }

    private final class TransferCoordinatorListener implements com.codyedwin.hubvault.transfer.TransferCoordinator.Listener {
        @Override
        public void onTransfersChanged() {
            if (root != null) {
                refreshTransferState();
            }
        }
    }

    @Override
    protected View build(LayoutInflater inflater, ViewGroup parent) {
        View v = inflater.inflate(R.layout.screen_item_detail, parent, false);
        nameView = v.findViewById(R.id.detail_name);
        badgeView = v.findViewById(R.id.detail_badge);
        sizeLine = v.findViewById(R.id.detail_size_line);
        iconView = v.findViewById(R.id.detail_icon);
        metaContainer = v.findViewById(R.id.detail_meta_container);
        progressBox = v.findViewById(R.id.detail_progress_box);
        progressText = v.findViewById(R.id.detail_progress_text);
        progressBar = v.findViewById(R.id.detail_progress);
        status = v.findViewById(R.id.detail_status);
        btnDownload = v.findViewById(R.id.btn_download);
        btnVerify = v.findViewById(R.id.btn_verify);
        btnCopy = v.findViewById(R.id.btn_copy_path);
        btnDelete = v.findViewById(R.id.btn_delete);

        vault = graph.repository().activeVault();
        item = vault == null ? null : graph.repository().findCachedItem(vault, fileId);
        host.setTopBar(host.context().getString(R.string.title_item_detail),
                item != null ? item.name() : "", true, 0, null);

        if (item == null) {
            nameView.setText(R.string.detail_missing);
            badgeView.setVisibility(View.GONE);
            sizeLine.setVisibility(View.GONE);
            btnDownload.setVisibility(View.GONE);
            btnVerify.setVisibility(View.GONE);
            btnCopy.setVisibility(View.GONE);
            btnDelete.setVisibility(View.GONE);
            status.setText(R.string.detail_missing);
            return v;
        }

        VaultManifest m = item.manifest();
        iconView.setImageResource(Format.fileIcon(m.mime(), m.name()));
        iconView.setImageTintList(android.content.res.ColorStateList.valueOf(
                Format.fileTint(host.context(), m.mime(), m.name())));
        nameView.setText(m.name());
        if (m.isEncrypted()) {
            badgeView.setText(R.string.detail_badge_encrypted);
            badgeView.setTextColor(host.context().getColor(R.color.accent));
        } else {
            badgeView.setText(R.string.detail_badge_plain);
            badgeView.setTextColor(host.context().getColor(R.color.text_secondary));
        }
        sizeLine.setText(Format.bytes(m.size()) + " \u00b7 " + m.chunkCount() + " chunk"
                + (m.chunkCount() == 1 ? "" : "s"));

        addMeta(R.string.detail_label_file_id, m.id().toString(), true, 11);
        addMeta(R.string.detail_label_plain_size,
                Format.bytes(m.size()) + " (" + m.size() + " bytes)", false, 12);
        addMeta(R.string.detail_label_stored_size,
                Format.bytes(item.storedSize()) + " (" + item.storedSize() + " bytes)", false, 12);
        addMeta(R.string.detail_label_chunk_size,
                ChunkSize.label(m.chunkSize()) + " (" + m.chunkSize() + " bytes)", false, 12);
        addMeta(R.string.detail_label_chunks,
                String.valueOf(m.chunkCount()) + " \u00b7 indexes 000000\u2013"
                        + String.format(Locale.US, "%06d", m.chunkCount() - 1), false, 12);
        addMeta(R.string.detail_label_sha256, m.sha256(), true, 10);
        addMeta(R.string.detail_label_created, Format.date(m.createdAt()) + "  ("
                + m.createdAt() + ")", false, 11);
        addMeta(R.string.detail_label_repo_path, item.manifestPath(), true, 10);
        addMeta(R.string.detail_label_encryption, m.isEncrypted()
                ? host.context().getString(R.string.detail_encryption_fmt)
                : host.context().getString(R.string.detail_encryption_plain), false, 11);

        btnDownload.setOnClickListener(v1 -> onDownload());
        btnVerify.setOnClickListener(v1 -> onVerify());
        btnCopy.setOnClickListener(v1 -> {
            host.copyToClipboard("HubVault path", item.manifestPath());
            status.setText(R.string.detail_copy_done);
        });
        btnDelete.setOnClickListener(v1 -> onDelete());
        return v;
    }

    private void addMeta(int labelRes, String value, boolean mono, float sp) {
        View row = LayoutInflater.from(host.context()).inflate(R.layout.meta_row, metaContainer,
                false);
        ((TextView) row.findViewById(R.id.meta_label)).setText(labelRes);
        TextView valueView = row.findViewById(R.id.meta_value);
        valueView.setText(value);
        if (mono) {
            valueView.setTypeface(Typeface.MONOSPACE);
        }
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        metaContainer.addView(row);
    }

    @Override
    public void onResume() {
        graph.coordinator().addListener(coordinatorListener);
        refreshTransferState();
    }

    @Override
    public void onDestroy() {
        graph.coordinator().removeListener(coordinatorListener);
    }

    private void refreshTransferState() {
        if (item == null || busy) {
            return;
        }
        List<TransferRecord> transfers = graph.coordinator().listTransfers();
        TransferRecord latest = null;
        for (TransferRecord r : transfers) {
            if (r.direction == TransferRecord.Direction.DOWNLOAD
                    && item.fileId().toString().equals(r.fileId)) {
                latest = r;
                break;
            }
        }
        if (latest == null) {
            return;
        }
        switch (latest.status) {
            case RUNNING:
            case QUEUED:
                showProgress(false, latest.status == TransferRecord.Status.QUEUED
                        ? "Download queued\u2026"
                        : "Downloading " + latest.percent() + "% \u00b7 chunk "
                        + latest.chunkCount, latest.percent());
                break;
            case PAUSED:
                showProgress(false, "Download paused at " + latest.percent()
                        + "%. Resume it from Transfers.", latest.percent());
                break;
            case INTERRUPTED:
            case FAILED:
                showProgress(false, "Download failed: "
                        + (latest.error == null ? "unknown error" : latest.error), 0);
                break;
            case COMPLETED:
                progressBox.setVisibility(View.GONE);
                if (latest.id != shownTransferId) {
                    shownTransferId = latest.id;
                    host.showDownloadSuccess(latest);
                }
                break;
            default:
                break;
        }
    }

    private void showProgress(boolean indeterminate, String text, int percent) {
        progressBox.setVisibility(View.VISIBLE);
        progressText.setText(text);
        progressBar.setIndeterminate(indeterminate);
        if (!indeterminate) {
            progressBar.setProgress(percent);
        }
    }

    private void onDownload() {
        if (busy) {
            return;
        }
        if (item.encrypted()) {
            host.promptPassphrase(host.context().getString(R.string.pass_title),
                    host.context().getString(R.string.pass_message_decrypt), true, false,
                    (passphrase, remember) -> host.launchCreateDocument(item.name(), item.mime(),
                            item.fileId().toString(), passphrase));
        } else {
            host.launchCreateDocument(item.name(), item.mime(), item.fileId().toString(), null);
        }
    }

    private void onVerify() {
        if (busy) {
            return;
        }
        final String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            host.showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        if (item.encrypted()) {
            host.promptPassphrase(host.context().getString(R.string.pass_title),
                    "Enter the passphrase to verify and authenticate " + item.name() + ".",
                    true, false, (passphrase, remember) -> startVerify(token, passphrase));
        } else {
            startVerify(token, null);
        }
    }

    private void startVerify(String token, char[] passphrase) {
        busy = true;
        setButtonsEnabled(false);
        status.setText(R.string.detail_verifying);
        showProgress(true, host.context().getString(R.string.detail_verifying), 0);
        final SavedVault verifyVault = vault;
        final VaultItem verifyItem = item;
        final char[] pass = passphrase == null ? null : passphrase.clone();
        TransferListener listener = new TransferListener() {
            @Override
            public void onProgress(long bytesDone, long totalBytes) {
                final int pct = totalBytes <= 0 ? 0
                        : (int) Math.min(100, bytesDone * 100L / totalBytes);
                graph.post(() -> {
                    if (!busy) {
                        return;
                    }
                    showProgress(false, host.context().getString(R.string.detail_verifying)
                            + " " + Format.bytes(bytesDone) + " / " + Format.bytes(totalBytes), pct);
                });
            }
        };
        graph.io().execute(() -> {
            try {
                VerificationReport report = graph.repository().verifyItem(verifyVault, token,
                        verifyItem.fileId(), pass, listener,
                        com.codyedwin.hubvault.core.vault.CancellationToken.NONE);
                graph.post(() -> {
                    busy = false;
                    setButtonsEnabled(true);
                    progressBox.setVisibility(View.GONE);
                    status.setText("Verified " + Format.date(java.time.Instant.now().toString())
                            + " \u00b7 " + report.chunkCount() + " chunks \u00b7 SHA-256 matches");
                    host.showInfo(host.context().getString(R.string.detail_verify_title),
                            "All " + report.chunkCount() + " chunks and the whole-file SHA-256 "
                                    + "verified.\n\nSize: " + Format.bytes(report.bytesVerified())
                                    + "\nSHA-256: " + report.sha256()
                                    + (report.encrypted()
                                    ? "\nEncryption: AES-256-GCM tag verified on every chunk."
                                    : "\nEncryption: none (plaintext chunks)."));
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    busy = false;
                    setButtonsEnabled(true);
                    progressBox.setVisibility(View.GONE);
                    String message = ErrorMessages.describe(t);
                    status.setText("Verification failed: " + message);
                    host.showInfo(host.context().getString(R.string.detail_verify_failed), message);
                });
            } finally {
                if (pass != null) {
                    java.util.Arrays.fill(pass, '\0');
                }
            }
        });
    }

    private void onDelete() {
        if (busy) {
            return;
        }
        host.confirm(host.context().getString(R.string.detail_delete_title),
                host.context().getString(R.string.detail_delete_body) + "\n\n" + item.name()
                        + "\n" + item.manifestPath(),
                this::startDelete);
    }

    private void startDelete() {
        final String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            host.showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        busy = true;
        setButtonsEnabled(false);
        status.setText(R.string.detail_deleting);
        showProgress(true, host.context().getString(R.string.detail_deleting), 0);
        final SavedVault deleteVault = vault;
        final VaultItem deleteItem = item;
        graph.io().execute(() -> {
            try {
                graph.repository().deleteItem(deleteVault, token, deleteItem.fileId());
                graph.post(() -> {
                    busy = false;
                    host.toast("File deleted from " + deleteVault.fullName());
                    host.backToLibraryAndRefresh();
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    busy = false;
                    setButtonsEnabled(true);
                    progressBox.setVisibility(View.GONE);
                    String message = ErrorMessages.describe(t);
                    status.setText("Delete failed: " + message);
                    host.showInfo(host.context().getString(R.string.detail_delete_failed), message);
                });
            }
        });
    }

    private void setButtonsEnabled(boolean enabled) {
        btnDownload.setEnabled(enabled);
        btnVerify.setEnabled(enabled);
        btnCopy.setEnabled(enabled);
        btnDelete.setEnabled(enabled);
    }
}
