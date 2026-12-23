package com.codyedwin.hubvault.ui;

import android.content.Context;
import android.view.ViewGroup;

import com.codyedwin.hubvault.AppGraph;
import com.codyedwin.hubvault.data.TransferRecord;

/** Navigation and platform services the screens use; implemented by MainActivity. */
public interface ScreenHost {
    Context context();

    AppGraph graph();

    ViewGroup screenContainer();

    void setTopBar(String title, String subtitle, boolean showBack, int actionIconRes,
                   Runnable action);

    void showLibraryTab();

    void showTransfersTab();

    void showSettingsTab();

    void openVaultEdit(long vaultId, boolean onboarding);

    void openItemDetail(String fileId);

    void backToLibraryAndRefresh();

    void launchDocumentPicker(com.codyedwin.hubvault.core.layout.FileId folderId,
                              String folderPath);

    void launchFolderUpload(com.codyedwin.hubvault.core.layout.FileId parentFolderId,
                            String parentFolderPath);

    void launchFolderDownload(String folderId);

    void launchCreateDocument(String name, String mime, String fileId, char[] passphrase);

    void promptPassphrase(String title, String message, boolean allowRemember,
                          boolean defaultRemember, PassphraseCallback callback);

    void rememberPassphraseIfRequested(boolean remember, char[] passphrase);

    void showDownloadSuccess(TransferRecord record);

    void showInfo(String title, String message);

    void confirm(String title, String message, Runnable onConfirm);

    void toast(String message);

    void resumeTransfer(long id);

    void copyToClipboard(String label, String text);
}
