package com.codyedwin.hubvault.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.chunk.ChunkSize;

import java.util.Arrays;
import java.util.List;

/** Upload options dialog: chunk size, optional AES-256-GCM encryption and passphrase. */
public final class UploadDialog {
    public interface Callback {
        void onUploadConfirmed(List<UploadItem> items, int chunkSize, boolean encrypt,
                               char[] passphrase, boolean remember);
    }

    private UploadDialog() {}

    public static void show(Context context, List<UploadItem> items, int defaultChunkSize,
                            boolean defaultEncrypt, String rememberedPassphrase,
                            String destinationFolder, Callback callback) {
        String summaryText;
        if (items.size() == 1) {
            UploadItem one = items.get(0);
            summaryText = context.getString(R.string.upload_summary_one, one.name,
                    Format.bytes(one.size));
        } else {
            long total = 0;
            for (UploadItem i : items) {
                total += Math.max(0, i.size);
            }
            summaryText = context.getString(R.string.upload_summary_many, items.size(),
                    Format.bytes(total));
        }
        showInternal(context, items, summaryText, defaultChunkSize, defaultEncrypt,
                rememberedPassphrase, destinationFolder, callback);
    }

    /** Folder upload (or any custom summary): destination folder is shown in the dialog. */
    public static void showWithSummary(Context context, String summaryText, int defaultChunkSize,
                                       boolean defaultEncrypt, String rememberedPassphrase,
                                       String destinationFolder, Callback callback) {
        showInternal(context, java.util.Collections.<UploadItem>emptyList(), summaryText,
                defaultChunkSize, defaultEncrypt, rememberedPassphrase, destinationFolder,
                callback);
    }

    private static void showInternal(Context context, List<UploadItem> items, String summaryText,
                                     int defaultChunkSize, boolean defaultEncrypt,
                                     String rememberedPassphrase, String destinationFolder,
                                     Callback callback) {
        LayoutInflater inflater = LayoutInflater.from(context);
        View view = inflater.inflate(R.layout.dialog_upload_options, null);
        TextView summary = view.findViewById(R.id.upload_summary);
        TextView chunkValue = view.findViewById(R.id.upload_chunk_value);
        View chunkRow = view.findViewById(R.id.upload_chunk_row);
        CheckBox encrypt = view.findViewById(R.id.upload_encrypt);
        EditText pass = view.findViewById(R.id.upload_passphrase);
        CheckBox remember = view.findViewById(R.id.upload_remember);
        TextView error = view.findViewById(R.id.upload_error);

        String destination = destinationFolder == null || destinationFolder.isEmpty()
                ? "Root" : destinationFolder;
        summary.setText(summaryText + "\nDestination: " + destination);

        final int[] chosenChunk = {ChunkSize.isAllowed(defaultChunkSize)
                ? defaultChunkSize : ChunkSize.DEFAULT};
        chunkValue.setText(ChunkSize.label(chosenChunk[0]) + " · " + ChunkSize.describe(chosenChunk[0])
                + " · " + (chosenChunk[0] == ChunkSize.DEFAULT ? "recommended" : "per file"));

        encrypt.setChecked(defaultEncrypt);
        boolean hasRemembered = rememberedPassphrase != null && !rememberedPassphrase.isEmpty();
        if (hasRemembered) {
            pass.setText(rememberedPassphrase);
        }
        remember.setChecked(defaultEncrypt && hasRemembered);
        pass.setEnabled(defaultEncrypt);
        remember.setEnabled(defaultEncrypt);

        encrypt.setOnCheckedChangeListener((buttonView, isChecked) -> {
            pass.setEnabled(isChecked);
            remember.setEnabled(isChecked);
            if (!isChecked) {
                error.setVisibility(View.GONE);
            }
        });

        chunkRow.setOnClickListener(v -> {
            String[] labels = new String[ChunkSize.OPTIONS.length];
            int checked = 0;
            for (int i = 0; i < ChunkSize.OPTIONS.length; i++) {
                int option = ChunkSize.OPTIONS[i];
                labels[i] = ChunkSize.label(option) + " · " + ChunkSize.describe(option)
                        + (option == ChunkSize.DEFAULT ? " (recommended)" : "");
                if (option == chosenChunk[0]) {
                    checked = i;
                }
            }
            new AlertDialog.Builder(context)
                    .setTitle(R.string.settings_chunk_dialog)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        chosenChunk[0] = ChunkSize.OPTIONS[which];
                        chunkValue.setText(ChunkSize.label(chosenChunk[0]) + " · "
                                + ChunkSize.describe(chosenChunk[0]));
                        dialog.dismiss();
                    })
                    .setNegativeButton(R.string.common_cancel, null)
                    .show();
        });

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setView(view)
                .setNegativeButton(R.string.upload_cancel, null)
                .setPositiveButton(R.string.upload_start, null)
                .create();
        dialog.setOnShowListener(d -> {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setOnClickListener(v -> {
                boolean enc = encrypt.isChecked();
                String text = pass.getText().toString();
                if (enc && text.isEmpty()) {
                    error.setText(R.string.upload_error_pass);
                    error.setVisibility(View.VISIBLE);
                    return;
                }
                error.setVisibility(View.GONE);
                char[] chars = enc ? text.toCharArray() : new char[0];
                boolean rem = enc && remember.isChecked();
                callback.onUploadConfirmed(items, chosenChunk[0], enc, chars, rem);
                Arrays.fill(chars, '\0');
                dialog.dismiss();
            });
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dialog.show();
    }
}
