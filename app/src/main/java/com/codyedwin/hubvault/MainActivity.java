package com.codyedwin.hubvault;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.TransferRecord;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.saf.FolderExporter;
import com.codyedwin.hubvault.saf.FolderTree;
import com.codyedwin.hubvault.saf.FolderUploader;
import com.codyedwin.hubvault.saf.SafFiles;
import com.codyedwin.hubvault.transfer.TransferCoordinator;
import com.codyedwin.hubvault.ui.BaseScreen;
import com.codyedwin.hubvault.ui.Format;
import com.codyedwin.hubvault.ui.ItemDetailScreen;
import com.codyedwin.hubvault.ui.LibraryScreen;
import com.codyedwin.hubvault.ui.PassphraseCallback;
import com.codyedwin.hubvault.ui.ScreenHost;
import com.codyedwin.hubvault.ui.SettingsScreen;
import com.codyedwin.hubvault.ui.TransfersScreen;
import com.codyedwin.hubvault.ui.UploadDialog;
import com.codyedwin.hubvault.ui.UploadItem;
import com.codyedwin.hubvault.ui.VaultEditScreen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * Single-activity host: top bar, bottom navigation, screen switching, SAF
 * document pickers and dialogs. All protocol, crypto and persistence logic
 * lives behind the repository/coordinator/core layers.
 */
public class MainActivity extends AppCompatActivity implements ScreenHost {
    public static final String EXTRA_OPEN_TRANSFERS = "open_transfers";

    private static final int REQ_PICK = 1001;
    private static final int REQ_CREATE = 1002;
    private static final int REQ_NOTIFICATIONS = 1003;
    private static final int REQ_TREE_UPLOAD = 1004;
    private static final int REQ_TREE_DOWNLOAD = 1005;

    private static final String STATE_TAB = "tab";
    private static final String STATE_PUSHED = "pushed";
    private static final String STATE_VAULT_ID = "edit_vault_id";
    private static final String STATE_ONBOARDING = "edit_onboarding";
    private static final String STATE_FILE_ID = "detail_file_id";
    private static final String STATE_PENDING_DOWNLOAD_FILE = "pending_download_file";
    private static final String STATE_PENDING_UPLOAD_FOLDER = "pending_upload_folder";
    private static final String STATE_PENDING_UPLOAD_PATH = "pending_upload_path";
    private static final String STATE_PENDING_TREE_FOLDER = "pending_tree_folder";
    private static final String STATE_PENDING_TREE_PATH = "pending_tree_path";
    private static final String STATE_PENDING_DOWNLOAD_FOLDER = "pending_download_folder";

    private AppGraph graph;
    private FrameLayout container;
    private LinearLayout bottomNav;
    private TextView topTitle;
    private TextView topSubtitle;
    private ImageButton btnBack;
    private ImageButton btnTopAction;
    private View navLibrary;
    private View navTransfers;
    private View navSettings;
    private ImageView navLibraryIcon;
    private ImageView navTransfersIcon;
    private ImageView navSettingsIcon;
    private TextView navLibraryLabel;
    private TextView navTransfersLabel;
    private TextView navSettingsLabel;

    private BaseScreen current;
    private int currentTab;
    private int pushedType; // 0 none, 1 vault edit, 2 item detail
    private long editVaultId;
    private boolean editOnboarding;
    private String detailFileId;

    private String pendingDownloadFileId;
    private char[] pendingDownloadPassphrase;
    private FileId pendingUploadFolderId;
    private String pendingUploadFolderPath;
    private FileId pendingTreeParentId;
    private String pendingTreeParentPath;
    private String pendingDownloadFolderId;
    private AlertDialog progressDialog;
    private final Set<Long> shownSuccessIds = new HashSet<>();
    private boolean notificationPermissionAsked;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        graph = HubVaultApp.graphFrom(this);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        container = findViewById(R.id.screen_container);
        bottomNav = findViewById(R.id.bottom_nav);
        topTitle = findViewById(R.id.top_title);
        topSubtitle = findViewById(R.id.top_subtitle);
        btnBack = findViewById(R.id.btn_back);
        btnTopAction = findViewById(R.id.btn_top_action);
        navLibrary = findViewById(R.id.nav_library);
        navTransfers = findViewById(R.id.nav_transfers);
        navSettings = findViewById(R.id.nav_settings);
        navLibraryIcon = findViewById(R.id.nav_library_icon);
        navTransfersIcon = findViewById(R.id.nav_transfers_icon);
        navSettingsIcon = findViewById(R.id.nav_settings_icon);
        navLibraryLabel = findViewById(R.id.nav_library_label);
        navTransfersLabel = findViewById(R.id.nav_transfers_label);
        navSettingsLabel = findViewById(R.id.nav_settings_label);

        btnBack.setOnClickListener(v -> onBackPressed());
        navLibrary.setOnClickListener(v -> showTab(0));
        navTransfers.setOnClickListener(v -> showTab(1));
        navSettings.setOnClickListener(v -> showTab(2));

        final View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(bars.bottom, ime.bottom);
            v.setPadding(bars.left, bars.top, bars.right, bottom);
            return insets;
        });

        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt(STATE_TAB, 0);
            pushedType = savedInstanceState.getInt(STATE_PUSHED, 0);
            editVaultId = savedInstanceState.getLong(STATE_VAULT_ID, 0);
            editOnboarding = savedInstanceState.getBoolean(STATE_ONBOARDING, false);
            detailFileId = savedInstanceState.getString(STATE_FILE_ID);
            pendingDownloadFileId = savedInstanceState.getString(STATE_PENDING_DOWNLOAD_FILE);
            String uf = savedInstanceState.getString(STATE_PENDING_UPLOAD_FOLDER);
            pendingUploadFolderId = uf == null ? null : FileId.parse(uf);
            pendingUploadFolderPath = savedInstanceState.getString(STATE_PENDING_UPLOAD_PATH);
            String tf = savedInstanceState.getString(STATE_PENDING_TREE_FOLDER);
            pendingTreeParentId = tf == null ? null : FileId.parse(tf);
            pendingTreeParentPath = savedInstanceState.getString(STATE_PENDING_TREE_PATH);
            pendingDownloadFolderId = savedInstanceState.getString(STATE_PENDING_DOWNLOAD_FOLDER);
        }

        askNotificationPermissionOnce();

        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_OPEN_TRANSFERS, false)) {
            getIntent().removeExtra(EXTRA_OPEN_TRANSFERS);
            pushedType = 0;
            currentTab = 1;
        }
        restoreScreen();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_TRANSFERS, false)) {
            intent.removeExtra(EXTRA_OPEN_TRANSFERS);
            showTransfersTab();
        }
    }

    private void restoreScreen() {
        if (pushedType == 2 && detailFileId != null) {
            setScreen(new ItemDetailScreen(this, detailFileId));
        } else if (pushedType == 1) {
            setScreen(new VaultEditScreen(this, editVaultId, editOnboarding));
        } else {
            pushedType = 0;
            setScreen(tabScreen(currentTab));
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, currentTab);
        outState.putInt(STATE_PUSHED, pushedType);
        outState.putLong(STATE_VAULT_ID, editVaultId);
        outState.putBoolean(STATE_ONBOARDING, editOnboarding);
        outState.putString(STATE_FILE_ID, detailFileId);
        outState.putString(STATE_PENDING_DOWNLOAD_FILE, pendingDownloadFileId);
        outState.putString(STATE_PENDING_UPLOAD_FOLDER,
                pendingUploadFolderId == null ? null : pendingUploadFolderId.toString());
        outState.putString(STATE_PENDING_UPLOAD_PATH, pendingUploadFolderPath);
        outState.putString(STATE_PENDING_TREE_FOLDER,
                pendingTreeParentId == null ? null : pendingTreeParentId.toString());
        outState.putString(STATE_PENDING_TREE_PATH, pendingTreeParentPath);
        outState.putString(STATE_PENDING_DOWNLOAD_FOLDER, pendingDownloadFolderId);
    }

    @Override
    protected void onDestroy() {
        if (current != null) {
            current.onDestroy();
            current = null;
        }
        wipePendingDownload();
        dismissProgressDialog();
        super.onDestroy();
    }

    private void askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationPermissionAsked) {
            notificationPermissionAsked = true;
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // Denial only hides the progress notification; transfers still run.
    }

    // ------------------------------------------------------------- navigation

    private BaseScreen tabScreen(int tab) {
        if (tab == 1) {
            return new TransfersScreen(this);
        }
        if (tab == 2) {
            return new SettingsScreen(this);
        }
        return new LibraryScreen(this);
    }

    private void setScreen(BaseScreen screen) {
        if (current != null) {
            current.onDestroy();
        }
        current = screen;
        container.removeAllViews();
        container.addView(screen.createView());
        boolean showNav = pushedType == 0;
        bottomNav.setVisibility(showNav ? View.VISIBLE : View.GONE);
        if (showNav) {
            updateBottomNav(currentTab);
        }
        screen.onResume();
    }

    private void showTab(int tab) {
        currentTab = tab;
        pushedType = 0;
        setScreen(tabScreen(tab));
    }

    private void updateBottomNav(int tab) {
        int accent = ContextCompat.getColor(this, R.color.accent);
        int secondary = ContextCompat.getColor(this, R.color.text_secondary);
        boolean lib = tab == 0;
        boolean tr = tab == 1;
        boolean set = tab == 2;
        navLibraryIcon.setImageTintList(android.content.res.ColorStateList.valueOf(lib ? accent : secondary));
        navTransfersIcon.setImageTintList(android.content.res.ColorStateList.valueOf(tr ? accent : secondary));
        navSettingsIcon.setImageTintList(android.content.res.ColorStateList.valueOf(set ? accent : secondary));
        navLibraryLabel.setTextColor(lib ? accent : secondary);
        navTransfersLabel.setTextColor(tr ? accent : secondary);
        navSettingsLabel.setTextColor(set ? accent : secondary);
        navLibrary.setBackgroundResource(lib ? R.drawable.bg_tab_active : 0);
        navTransfers.setBackgroundResource(tr ? R.drawable.bg_tab_active : 0);
        navSettings.setBackgroundResource(set ? R.drawable.bg_tab_active : 0);
        navLibrary.setSelected(lib);
        navTransfers.setSelected(tr);
        navSettings.setSelected(set);
    }

    @Override
    public void onBackPressed() {
        if (pushedType != 0) {
            showTab(currentTab);
            return;
        }
        if (currentTab != 0) {
            showTab(0);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------- ScreenHost

    @Override
    public Context context() {
        return this;
    }

    @Override
    public AppGraph graph() {
        return graph;
    }

    @Override
    public ViewGroup screenContainer() {
        return container;
    }

    @Override
    public void setTopBar(String title, String subtitle, boolean showBack, int actionIconRes,
                          Runnable action) {
        topTitle.setText(title);
        if (subtitle == null || subtitle.isEmpty()) {
            topSubtitle.setVisibility(View.GONE);
        } else {
            topSubtitle.setVisibility(View.VISIBLE);
            topSubtitle.setText(subtitle);
        }
        btnBack.setVisibility(showBack ? View.VISIBLE : View.GONE);
        if (actionIconRes != 0 && action != null) {
            btnTopAction.setImageResource(actionIconRes);
            btnTopAction.setVisibility(View.VISIBLE);
            btnTopAction.setOnClickListener(v -> action.run());
        } else {
            btnTopAction.setVisibility(View.GONE);
            btnTopAction.setOnClickListener(null);
        }
    }

    @Override
    public void showLibraryTab() {
        showTab(0);
    }

    @Override
    public void showTransfersTab() {
        showTab(1);
    }

    @Override
    public void showSettingsTab() {
        showTab(2);
    }

    @Override
    public void openVaultEdit(long vaultId, boolean onboarding) {
        pushedType = 1;
        editVaultId = vaultId;
        editOnboarding = onboarding;
        detailFileId = null;
        setScreen(new VaultEditScreen(this, vaultId, onboarding));
    }

    @Override
    public void openItemDetail(String fileId) {
        pushedType = 2;
        detailFileId = fileId;
        setScreen(new ItemDetailScreen(this, fileId));
    }

    @Override
    public void backToLibraryAndRefresh() {
        pushedType = 0;
        currentTab = 0;
        setScreen(new LibraryScreen(this));
    }

    // -------------------------------------------------------------- SAF flows

    @Override
    public void launchDocumentPicker(FileId folderId, String folderPath) {
        pendingUploadFolderId = folderId;
        pendingUploadFolderPath = folderPath;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (ActivityNotFoundException e) {
            toast("No document picker is available on this device");
        }
    }

    @Override
    public void launchFolderUpload(FileId parentFolderId, String parentFolderPath) {
        pendingTreeParentId = parentFolderId;
        pendingTreeParentPath = parentFolderPath;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_TREE_UPLOAD);
        } catch (ActivityNotFoundException e) {
            toast("No folder picker is available on this device");
        }
    }

    @Override
    public void launchFolderDownload(String folderId) {
        SavedVault vault = graph.repository().activeVault();
        if (vault == null) {
            toast("Add a vault first");
            return;
        }
        String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        pendingDownloadFolderId = folderId;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_TREE_DOWNLOAD);
        } catch (ActivityNotFoundException e) {
            toast("No folder picker is available on this device");
        }
    }

    @Override
    public void launchCreateDocument(String name, String mime, String fileId, char[] passphrase) {
        wipePendingDownload();
        pendingDownloadFileId = fileId;
        pendingDownloadPassphrase = passphrase == null ? null : passphrase.clone();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime == null || mime.trim().isEmpty() ? "application/octet-stream" : mime);
        intent.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, REQ_CREATE);
        } catch (ActivityNotFoundException e) {
            intent.setType("*/*");
            try {
                startActivityForResult(intent, REQ_CREATE);
            } catch (ActivityNotFoundException again) {
                wipePendingDownload();
                toast("No document provider is available on this device");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            if (resultCode == RESULT_OK && data != null) {
                handlePickedDocuments(data);
            }
            return;
        }
        if (requestCode == REQ_CREATE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                handleCreatedDocument(data.getData());
            } else {
                wipePendingDownload();
            }
            return;
        }
        if (requestCode == REQ_TREE_UPLOAD) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                persistTreePermission(tree);
                startFolderScan(tree);
            } else {
                pendingTreeParentId = null;
                pendingTreeParentPath = null;
            }
            return;
        }
        if (requestCode == REQ_TREE_DOWNLOAD) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && pendingDownloadFolderId != null) {
                Uri tree = data.getData();
                persistTreePermission(tree);
                startFolderDownloadFlow(tree);
            } else {
                pendingDownloadFolderId = null;
            }
        }
    }

    private void persistTreePermission(Uri treeUri) {
        try {
            getContentResolver().takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            try {
                getContentResolver().takePersistableUriPermission(treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // Transient grant still covers this session.
            }
        }
    }

    private void handlePickedDocuments(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) {
                    uris.add(uri);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        List<UploadItem> items = new ArrayList<>();
        for (Uri uri : uris) {
            SafFiles.persistRead(getContentResolver(), uri);
            SafFiles.DocumentMeta meta = SafFiles.query(getContentResolver(), uri);
            if (meta.size < 0) {
                toast("Could not determine the size of " + meta.name);
                continue;
            }
            items.add(new UploadItem(uri, meta.name, meta.mime, meta.size));
        }
        if (items.isEmpty()) {
            toast("No files selected");
            return;
        }
        SavedVault active = graph.repository().activeVault();
        if (active == null) {
            toast("Add a vault first");
            return;
        }
        char[] rememberedChars = graph.repository().getRememberedPassphrase();
        String remembered = rememberedChars == null ? null : new String(rememberedChars);
        if (rememberedChars != null) {
            Arrays.fill(rememberedChars, '\0');
        }
        UploadDialog.show(this, items, graph.settings().chunkSize(),
                graph.settings().defaultEncryption(), remembered,
                destinationLabel(pendingUploadFolderPath),
                (selected, chunkSize, encrypt, passphrase, remember) -> onUploadConfirmed(
                        selected, chunkSize, encrypt, passphrase, remember));
    }

    private void onUploadConfirmed(List<UploadItem> items, int chunkSize, boolean encrypt,
                                   char[] passphrase, boolean remember) {
        SavedVault vault = graph.repository().activeVault();
        if (vault == null) {
            toast("Add a vault first");
            return;
        }
        String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        if (remember) {
            rememberPassphraseIfRequested(true, passphrase);
        }
        final FileId targetFolder = pendingUploadFolderId;
        final String targetPath = pendingUploadFolderPath;
        int queued = 0;
        String lastError = null;
        for (UploadItem item : items) {
            try {
                graph.coordinator().enqueueUpload(vault, item.uri, item.name, item.mime, item.size,
                        chunkSize, encrypt, encrypt ? passphrase : new char[0], targetFolder,
                        targetPath);
                queued++;
            } catch (Throwable t) {
                lastError = ErrorMessages.describe(t);
            }
        }
        if (queued > 0) {
            toast(getString(R.string.upload_queued, queued));
            showTransfersTab();
        }
        if (lastError != null) {
            showInfo("Could not queue upload", lastError);
        }
    }

    private void handleCreatedDocument(Uri uri) {
        SafFiles.persistWrite(getContentResolver(), uri);
        final String fileId = pendingDownloadFileId;
        final char[] pass = pendingDownloadPassphrase;
        pendingDownloadFileId = null;
        pendingDownloadPassphrase = null;
        try {
            if (fileId == null) {
                return;
            }
            SavedVault vault = graph.repository().activeVault();
            com.codyedwin.hubvault.core.vault.VaultItem item = vault == null ? null
                    : graph.repository().findCachedItem(vault, fileId);
            if (vault == null || item == null) {
                toast("File is no longer in the library cache");
                return;
            }
            graph.coordinator().enqueueDownload(vault, item, uri, pass);
            toast("Download queued");
        } catch (Throwable t) {
            showInfo("Could not start download", ErrorMessages.describe(t));
        } finally {
            if (pass != null) {
                Arrays.fill(pass, '\0');
            }
        }
    }

    private void wipePendingDownload() {
        pendingDownloadFileId = null;
        if (pendingDownloadPassphrase != null) {
            Arrays.fill(pendingDownloadPassphrase, '\0');
            pendingDownloadPassphrase = null;
        }
    }

    // ---------------------------------------------------------- folder flows

    private static String destinationLabel(String folderPath) {
        return folderPath == null || folderPath.isEmpty() ? "Root" : folderPath;
    }

    private void showProgressDialog(String title, String detail) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (progressDialog != null && progressDialog.isShowing()) {
            updateProgressDialog(detail);
            return;
        }
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_progress, null);
        ((TextView) v.findViewById(R.id.progress_title)).setText(title);
        ((TextView) v.findViewById(R.id.progress_detail)).setText(detail);
        progressDialog = new AlertDialog.Builder(this)
                .setView(v)
                .setCancelable(false)
                .create();
        progressDialog.show();
    }

    private void updateProgressDialog(String detail) {
        if (progressDialog != null && progressDialog.isShowing()) {
            TextView text = progressDialog.findViewById(R.id.progress_detail);
            if (text != null) {
                text.setText(detail);
            }
        }
    }

    private void dismissProgressDialog() {
        if (progressDialog != null) {
            try {
                progressDialog.dismiss();
            } catch (RuntimeException ignored) {
                // Activity window may already be gone.
            }
            progressDialog = null;
        }
    }

    private void startFolderScan(final Uri treeUri) {
        final SavedVault vault = graph.repository().activeVault();
        if (vault == null) {
            toast("Add a vault first");
            return;
        }
        final String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        final FileId parentId = pendingTreeParentId;
        final String parentPath = pendingTreeParentPath;
        showProgressDialog("Scanning folder\u2026", "Reading folders and files");
        graph.io().execute(() -> {
            try {
                final FolderTree.ScanResult scan = FolderTree.scan(this, treeUri);
                graph.post(() -> {
                    dismissProgressDialog();
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    showFolderUploadOptions(scan, parentId, parentPath, vault, token);
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    dismissProgressDialog();
                    showInfo("Could not scan folder", ErrorMessages.describe(t));
                });
            }
        });
    }

    private void showFolderUploadOptions(final FolderTree.ScanResult scan,
                                         final FileId parentId, final String parentPath,
                                         final SavedVault vault, final String token) {
        String summary = "Folder \"" + scan.root.name + "\" \u00b7 " + scan.fileCount
                + " file" + (scan.fileCount == 1 ? "" : "s") + " \u00b7 "
                + scan.folderCount + " folder" + (scan.folderCount == 1 ? "" : "s")
                + (scan.warnings.isEmpty() ? "" : " \u00b7 " + scan.warnings.size()
                + " skipped");
        char[] rememberedChars = graph.repository().getRememberedPassphrase();
        String remembered = rememberedChars == null ? null : new String(rememberedChars);
        if (rememberedChars != null) {
            Arrays.fill(rememberedChars, '\0');
        }
        UploadDialog.showWithSummary(this, summary, graph.settings().chunkSize(),
                graph.settings().defaultEncryption(), remembered, destinationLabel(parentPath),
                (items, chunkSize, encrypt, passphrase, remember) -> {
                    if (remember) {
                        rememberPassphraseIfRequested(true, passphrase);
                    }
                    char[] passClone = encrypt ? passphrase.clone() : null;
                    startFolderImport(scan, vault, token, parentId, parentPath, chunkSize,
                            encrypt, passClone);
                });
    }

    private void startFolderImport(final FolderTree.ScanResult scan, final SavedVault vault,
                                   final String token, final FileId parentId,
                                   final String parentPath, final int chunkSize,
                                   final boolean encrypt, final char[] passphrase) {
        showProgressDialog("Uploading folder\u2026", "Creating folders in GitHub");
        graph.io().execute(() -> {
            try {
                FolderUploader.Result result = FolderUploader.run(graph, vault, token, parentId,
                        parentPath, scan.root, chunkSize, encrypt, passphrase,
                        message -> runOnUiThread(() -> updateProgressDialog(message)));
                if (passphrase != null) {
                    Arrays.fill(passphrase, '\0');
                }
                graph.post(() -> {
                    dismissProgressDialog();
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    String summary = "Created " + result.foldersCreated + " folder(s) \u00b7 queued "
                            + result.queuedFiles + " file(s)";
                    if (!result.errors.isEmpty()) {
                        showInfo("Folder upload finished with issues",
                                summary + "\n\n" + joinLines(result.errors));
                    } else {
                        toast(summary);
                    }
                    if (result.queuedFiles > 0) {
                        showTransfersTab();
                    } else {
                        showLibraryTab();
                    }
                });
            } catch (final Throwable t) {
                if (passphrase != null) {
                    Arrays.fill(passphrase, '\0');
                }
                graph.post(() -> {
                    dismissProgressDialog();
                    showInfo("Folder upload failed", ErrorMessages.describe(t));
                });
            }
        });
    }

    private void startFolderDownloadFlow(final Uri treeUri) {
        final SavedVault vault = graph.repository().activeVault();
        if (vault == null || pendingDownloadFolderId == null) {
            return;
        }
        final String token = graph.repository().getToken(vault.id);
        if (token == null || token.isEmpty()) {
            showInfo("No saved token", "Edit this vault and save an access token first.");
            return;
        }
        final FileId folderId;
        try {
            folderId = FileId.parse(pendingDownloadFolderId);
        } catch (RuntimeException e) {
            showInfo("Folder download failed", "Invalid folder id");
            return;
        }
        boolean hasEncrypted = subtreeHasEncrypted(vault, folderId);
        if (hasEncrypted) {
            promptPassphrase(getString(R.string.pass_title),
                    "This folder contains encrypted files. Enter the passphrase used for them.",
                    true, false, (passphrase, remember) -> {
                        char[] passClone = passphrase == null ? null : passphrase.clone();
                        startFolderExport(treeUri, vault, token, folderId, passClone);
                    });
        } else {
            startFolderExport(treeUri, vault, token, folderId, null);
        }
    }

    private boolean subtreeHasEncrypted(SavedVault vault, FileId rootFolderId) {
        List<VaultFolder> folders = graph.repository().loadCachedFolders(vault);
        Map<FileId, List<VaultFolder>> children = new HashMap<>();
        for (VaultFolder f : folders) {
            children.computeIfAbsent(f.parentId(), k -> new ArrayList<>()).add(f);
        }
        Set<FileId> subtree = new HashSet<>();
        java.util.ArrayDeque<FileId> queue = new java.util.ArrayDeque<>();
        queue.add(rootFolderId);
        subtree.add(rootFolderId);
        while (!queue.isEmpty()) {
            FileId cur = queue.removeFirst();
            for (VaultFolder child : children.getOrDefault(cur,
                    java.util.Collections.emptyList())) {
                if (subtree.add(child.id())) {
                    queue.addLast(child.id());
                }
            }
        }
        for (com.codyedwin.hubvault.core.vault.VaultItem item
                : graph.repository().loadCachedItems(vault)) {
            if (item.folderId() != null && subtree.contains(item.folderId())
                    && item.encrypted()) {
                return true;
            }
        }
        return false;
    }

    private void startFolderExport(final Uri treeUri, final SavedVault vault,
                                   final String token, final FileId folderId,
                                   final char[] passphrase) {
        showProgressDialog("Preparing folder download\u2026", "Reading folders from GitHub");
        graph.io().execute(() -> {
            try {
                FolderExporter.Result result = FolderExporter.run(this, graph, vault, token,
                        folderId, treeUri, passphrase,
                        message -> runOnUiThread(() -> updateProgressDialog(message)));
                if (passphrase != null) {
                    Arrays.fill(passphrase, '\0');
                }
                graph.post(() -> {
                    dismissProgressDialog();
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    String summary = "Created " + result.foldersCreated + " folder(s) \u00b7 queued "
                            + result.queuedFiles + " download(s)";
                    if (!result.warnings.isEmpty()) {
                        showInfo("Folder download queued",
                                summary + "\n\n" + joinLines(result.warnings));
                    } else {
                        toast(summary);
                    }
                    if (result.queuedFiles > 0) {
                        showTransfersTab();
                    } else {
                        showLibraryTab();
                    }
                });
            } catch (final Throwable t) {
                if (passphrase != null) {
                    Arrays.fill(passphrase, '\0');
                }
                graph.post(() -> {
                    dismissProgressDialog();
                    showInfo("Folder download failed", ErrorMessages.describe(t));
                });
            }
        });
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(lines.size(), 6);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append("\u2022 ").append(lines.get(i));
        }
        if (lines.size() > limit) {
            sb.append("\n\u2026 and ").append(lines.size() - limit).append(" more");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- dialogs

    @Override
    public void rememberPassphraseIfRequested(boolean remember, char[] passphrase) {
        if (!remember || passphrase == null || passphrase.length == 0) {
            return;
        }
        boolean ok = graph.repository().saveRememberedPassphrase(passphrase.clone());
        if (ok) {
            graph.settings().setRememberPassphrase(true);
        } else {
            toast(getString(R.string.settings_remember_failed));
        }
    }

    @Override
    public void promptPassphrase(String title, String message, boolean allowRemember,
                                 boolean defaultRemember, PassphraseCallback callback) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_passphrase, null);
        TextView titleView = view.findViewById(R.id.pass_title);
        TextView messageView = view.findViewById(R.id.pass_message);
        final EditText input = view.findViewById(R.id.pass_input);
        final CheckBox remember = view.findViewById(R.id.pass_remember);
        final TextView error = view.findViewById(R.id.pass_error);
        titleView.setText(title);
        messageView.setText(message);
        String remembered = graph.repository().tokens().getRememberedPassphrase();
        if (remembered != null && !remembered.isEmpty()) {
            input.setText(remembered);
        }
        remember.setVisibility(allowRemember ? View.VISIBLE : View.GONE);
        remember.setChecked(allowRemember && defaultRemember);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setNegativeButton(R.string.pass_cancel, null)
                .setPositiveButton(R.string.pass_ok, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = input.getText().toString();
                    if (text.isEmpty()) {
                        error.setVisibility(View.VISIBLE);
                        return;
                    }
                    error.setVisibility(View.GONE);
                    char[] chars = text.toCharArray();
                    boolean rem = allowRemember && remember.isChecked();
                    if (rem) {
                        rememberPassphraseIfRequested(true, chars);
                    }
                    callback.onPassphrase(chars, rem);
                    Arrays.fill(chars, '\0');
                    dialog.dismiss();
                }));
        dialog.show();
    }

    @Override
    public void resumeTransfer(long id) {
        try {
            if (graph.coordinator().canResumeWithoutPassphrase(id)) {
                graph.coordinator().resume(id, null);
                return;
            }
            promptPassphrase(getString(R.string.transfers_passphrase_title),
                    getString(R.string.transfers_passphrase_message), true, false,
                    (passphrase, remember) -> {
                        try {
                            graph.coordinator().resume(id, passphrase);
                        } catch (Throwable t) {
                            showInfo("Could not resume transfer", ErrorMessages.describe(t));
                        }
                    });
        } catch (Throwable t) {
            showInfo("Could not resume transfer", ErrorMessages.describe(t));
        }
    }

    @Override
    public void showDownloadSuccess(TransferRecord record) {
        if (!shownSuccessIds.add(record.id)) {
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_download_success, null);
        TextView name = view.findViewById(R.id.success_name);
        TextView detail = view.findViewById(R.id.success_detail);
        TextView sha = view.findViewById(R.id.success_sha);
        Button open = view.findViewById(R.id.btn_open);
        Button share = view.findViewById(R.id.btn_share);
        Button done = view.findViewById(R.id.btn_done);
        name.setText(record.name);
        detail.setText(getString(R.string.success_detail) + "  " + Format.bytes(record.size));
        String hash = "";
        if (record.manifestJson != null) {
            try {
                VaultManifest m = ManifestCodec.decode(record.manifestJson);
                hash = "SHA-256 " + m.sha256();
            } catch (RuntimeException ignored) {
                hash = "";
            }
        }
        sha.setText(hash);
        sha.setVisibility(hash.isEmpty() ? View.GONE : View.VISIBLE);
        final AlertDialog dialog = new AlertDialog.Builder(this).setView(view).create();
        open.setOnClickListener(v -> {
            openDownloaded(record, Intent.ACTION_VIEW);
            dialog.dismiss();
        });
        share.setOnClickListener(v -> openDownloaded(record, Intent.ACTION_SEND));
        done.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private void openDownloaded(TransferRecord record, String action) {
        if (record.destUri == null) {
            toast("Downloaded file location is unknown");
            return;
        }
        Uri uri = Uri.parse(record.destUri);
        try {
            if (Intent.ACTION_VIEW.equals(action)) {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, record.mime == null ? "*/*" : record.mime);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(i);
            } else {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(record.mime == null ? "*/*" : record.mime);
                i.putExtra(Intent.EXTRA_STREAM, uri);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, getString(R.string.success_share)));
            }
        } catch (ActivityNotFoundException e) {
            toast(getString(R.string.success_no_app));
        }
    }

    @Override
    public void showInfo(String title, String message) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.common_ok, null)
                .show();
    }

    @Override
    public void confirm(String title, String message, Runnable onConfirm) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.common_yes, (d, w) -> onConfirm.run())
                .show();
    }

    @Override
    public void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override
    public void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }
}
