package com.codyedwin.hubvault.ui;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.VaultRepository;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Drive-like library: vault selector, breadcrumb path bar (up + jump), folders
 * listed before files, search/sort, pull-to-refresh, folder menus (open,
 * rename, move, download folder, delete) and file menus (open, move, delete).
 */
public final class LibraryScreen extends BaseScreen {
    private static final int TAB = 0;

    private SavedVault activeVault;
    private List<VaultItem> allItems = new ArrayList<>();
    private List<VaultFolder> allFolders = new ArrayList<>();
    private List<String> skipped = new ArrayList<>();
    private List<Row> rows = new ArrayList<>();
    private String refreshError;
    private String tokenMissingError;
    private FileId currentFolderId;
    private int generation;
    private String emptyMode = "none";

    private TextView vaultLabel;
    private TextView vaultCoords;
    private TextView stats;
    private TextView warning;
    private TextView breadcrumb;
    private View breadcrumbRow;
    private ImageButton upButton;
    private View actionsRow;
    private Button btnNewFolder;
    private Button btnUploadFiles;
    private Button btnUploadFolder;
    private EditText search;
    private SwipeRefreshLayout swipe;
    private RecyclerView list;
    private View emptyView;
    private ImageView emptyIcon;
    private TextView emptyTitle;
    private TextView emptyBody;
    private Button emptyAction;
    private Button emptySecondary;
    private LibraryAdapter adapter;

    public LibraryScreen(ScreenHost host) {
        super(host);
    }

    @Override
    public int bottomTab() {
        return TAB;
    }

    private static final class Row {
        final VaultFolder folder;
        final VaultItem item;
        final int childFolders;
        final int childFiles;

        Row(VaultFolder folder, int childFolders, int childFiles) {
            this.folder = folder;
            this.item = null;
            this.childFolders = childFolders;
            this.childFiles = childFiles;
        }

        Row(VaultItem item) {
            this.folder = null;
            this.item = item;
            this.childFolders = 0;
            this.childFiles = 0;
        }
    }

    @Override
    protected View build(LayoutInflater inflater, ViewGroup parent) {
        View v = inflater.inflate(R.layout.screen_library, parent, false);
        vaultLabel = v.findViewById(R.id.vault_label);
        vaultCoords = v.findViewById(R.id.vault_coords);
        stats = v.findViewById(R.id.library_stats);
        warning = v.findViewById(R.id.library_warning);
        search = v.findViewById(R.id.search_input);
        swipe = v.findViewById(R.id.swipe_refresh);
        list = v.findViewById(R.id.library_list);
        emptyView = v.findViewById(R.id.library_empty);
        emptyIcon = v.findViewById(R.id.empty_icon);
        emptyTitle = v.findViewById(R.id.empty_title);
        emptyBody = v.findViewById(R.id.empty_body);
        emptyAction = v.findViewById(R.id.btn_empty_action);
        emptySecondary = v.findViewById(R.id.btn_empty_secondary);
        breadcrumb = v.findViewById(R.id.txt_breadcrumb);
        breadcrumbRow = v.findViewById(R.id.breadcrumb_row);
        upButton = v.findViewById(R.id.btn_folder_up);
        actionsRow = v.findViewById(R.id.library_actions);
        btnNewFolder = v.findViewById(R.id.btn_new_folder);
        btnUploadFiles = v.findViewById(R.id.btn_upload_files);
        btnUploadFolder = v.findViewById(R.id.btn_upload_folder);

        list.setLayoutManager(new LinearLayoutManager(host.context()));
        adapter = new LibraryAdapter();
        list.setAdapter(adapter);

        host.setTopBar(host.context().getString(R.string.title_library),
                host.context().getString(R.string.subtitle_library), false,
                R.drawable.ic_refresh, () -> load(true));

        v.findViewById(R.id.vault_card).setOnClickListener(x -> showVaultChooser());
        v.findViewById(R.id.btn_switch_vault).setOnClickListener(x -> showVaultChooser());
        v.findViewById(R.id.btn_sort).setOnClickListener(x -> showSortChooser());
        swipe.setColorSchemeResources(R.color.accent, R.color.accent_bright);
        swipe.setOnRefreshListener(() -> load(true));

        upButton.setOnClickListener(x -> {
            if (currentFolderId == null) {
                return;
            }
            VaultFolder cur = folderMap().get(currentFolderId);
            VaultFolder parentFolder = cur == null || cur.parentId() == null
                    ? null : folderMap().get(cur.parentId());
            currentFolderId = parentFolder == null ? null : parentFolder.id();
            search.setText("");
            applyFilterAndRender();
        });
        breadcrumb.setOnClickListener(x -> showBreadcrumbJump());
        btnNewFolder.setOnClickListener(x -> promptNewFolder());
        btnUploadFiles.setOnClickListener(x -> host.launchDocumentPicker(currentFolderId,
                currentFolderPath()));
        btnUploadFolder.setOnClickListener(x -> host.launchFolderUpload(currentFolderId,
                currentFolderPath()));

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                applyFilterAndRender();
            }
        });
        emptyAction.setOnClickListener(x -> onEmptyAction());
        emptySecondary.setOnClickListener(x -> onEmptySecondary());
        return v;
    }

    @Override
    public void onResume() {
        load(true);
    }

    /** Loads the offline cache (items + folders) first, then refreshes from GitHub. */
    public void load(boolean refresh) {
        final int gen = ++generation;
        activeVault = graph.repository().activeVault();
        refreshError = null;
        tokenMissingError = null;
        skipped = new ArrayList<>();
        if (activeVault == null) {
            allItems = new ArrayList<>();
            allFolders = new ArrayList<>();
            currentFolderId = null;
            bindVaultCard();
            applyFilterAndRender();
            swipe.setRefreshing(false);
            return;
        }
        allItems = graph.repository().loadCachedItems(activeVault);
        allFolders = graph.repository().loadCachedFolders(activeVault);
        if (currentFolderId != null && !folderMap().containsKey(currentFolderId)) {
            currentFolderId = null;
        }
        bindVaultCard();
        applyFilterAndRender();
        if (!refresh) {
            swipe.setRefreshing(false);
            return;
        }
        final String token = graph.repository().getToken(activeVault.id);
        if (token == null || token.isEmpty()) {
            tokenMissingError = "Saved token missing. Edit this vault to add an access token.";
            swipe.setRefreshing(false);
            applyFilterAndRender();
            return;
        }
        swipe.setRefreshing(true);
        final SavedVault vault = activeVault;
        graph.io().execute(() -> {
            try {
                final VaultRepository.RefreshResult result =
                        graph.repository().refreshLibrary(vault, token);
                graph.post(() -> {
                    if (gen != generation) {
                        return;
                    }
                    allItems = new ArrayList<>(result.items);
                    allFolders = new ArrayList<>(result.folders);
                    skipped = new ArrayList<>(result.skipped);
                    refreshError = null;
                    if (currentFolderId != null && !folderMap().containsKey(currentFolderId)) {
                        currentFolderId = null;
                    }
                    swipe.setRefreshing(false);
                    applyFilterAndRender();
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    if (gen != generation) {
                        return;
                    }
                    refreshError = ErrorMessages.describe(t);
                    swipe.setRefreshing(false);
                    applyFilterAndRender();
                });
            }
        });
    }

    private void bindVaultCard() {
        if (activeVault == null) {
            vaultLabel.setText(R.string.library_vault_none);
            vaultCoords.setText(R.string.library_vault_none_coords);
        } else {
            vaultLabel.setText(activeVault.label);
            vaultCoords.setText(activeVault.coordinates());
        }
    }

    private Map<FileId, VaultFolder> folderMap() {
        Map<FileId, VaultFolder> map = new HashMap<>();
        for (VaultFolder f : allFolders) {
            map.put(f.id(), f);
        }
        return map;
    }

    private static FileId effectiveParent(VaultFolder f, Map<FileId, VaultFolder> map) {
        if (f.parentId() == null || !map.containsKey(f.parentId()) || f.parentId().equals(f.id())) {
            return null;
        }
        return f.parentId();
    }

    private static FileId effectiveFolder(VaultItem item, Map<FileId, VaultFolder> map) {
        FileId id = item.folderId();
        return id != null && map.containsKey(id) ? id : null;
    }

    /** Ancestor chain of the current folder from root to the folder itself. */
    private List<VaultFolder> currentPath(Map<FileId, VaultFolder> map) {
        List<VaultFolder> path = new ArrayList<>();
        Set<FileId> seen = new HashSet<>();
        FileId cur = currentFolderId;
        while (cur != null && seen.add(cur)) {
            VaultFolder f = map.get(cur);
            if (f == null) {
                break;
            }
            path.add(0, f);
            cur = effectiveParent(f, map);
        }
        return path;
    }

    private String folderPathLabel(List<VaultFolder> path) {
        if (path.isEmpty()) {
            return "Root";
        }
        StringBuilder sb = new StringBuilder("Root");
        for (VaultFolder f : path) {
            sb.append(" / ").append(f.name());
        }
        return sb.toString();
    }

    /** Relative path used in transfer rows (empty for root). */
    private String currentFolderPath() {
        List<VaultFolder> path = currentPath(folderMap());
        StringBuilder sb = new StringBuilder();
        for (VaultFolder f : path) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(f.name());
        }
        return sb.toString();
    }

    private void applyFilterAndRender() {
        Map<FileId, VaultFolder> map = folderMap();
        if (currentFolderId != null && !map.containsKey(currentFolderId)) {
            currentFolderId = null;
        }
        Map<FileId, Integer> folderCounts = new HashMap<>();
        Map<FileId, Integer> fileCounts = new HashMap<>();
        for (VaultFolder f : allFolders) {
            FileId parent = effectiveParent(f, map);
            if (parent != null) {
                folderCounts.merge(parent, 1, Integer::sum);
            }
        }
        for (VaultItem item : allItems) {
            FileId folder = effectiveFolder(item, map);
            if (folder != null) {
                fileCounts.merge(folder, 1, Integer::sum);
            }
        }
        String query = search.getText().toString().trim();
        String needle = query.toLowerCase(Locale.getDefault());

        List<VaultFolder> childFolders = new ArrayList<>();
        for (VaultFolder f : allFolders) {
            if (!equalsNullable(effectiveParent(f, map), currentFolderId)) {
                continue;
            }
            if (needle.isEmpty() || f.name().toLowerCase(Locale.getDefault()).contains(needle)) {
                childFolders.add(f);
            }
        }
        childFolders.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));

        List<VaultItem> childItems = new ArrayList<>();
        for (VaultItem item : allItems) {
            if (equalsNullable(effectiveFolder(item, map), currentFolderId)) {
                childItems.add(item);
            }
        }
        childItems = LibraryUiModel.sortAndFilter(childItems, query, graph.settings().sortMode());

        List<Row> newRows = new ArrayList<>();
        for (VaultFolder f : childFolders) {
            newRows.add(new Row(f, folderCounts.getOrDefault(f.id(), 0),
                    fileCounts.getOrDefault(f.id(), 0)));
        }
        for (VaultItem item : childItems) {
            newRows.add(new Row(item));
        }
        rows = newRows;
        adapter.submit(rows);

        List<VaultFolder> path = currentPath(map);
        breadcrumb.setText(folderPathLabel(path));
        boolean hasVault = activeVault != null;
        breadcrumbRow.setVisibility(hasVault ? View.VISIBLE : View.GONE);
        actionsRow.setVisibility(hasVault ? View.VISIBLE : View.GONE);
        FileId parentId = null;
        if (currentFolderId != null) {
            VaultFolder cur = map.get(currentFolderId);
            parentId = cur == null ? null : effectiveParent(cur, map);
        }
        upButton.setEnabled(parentId != null || (currentFolderId != null));
        upButton.setAlpha(currentFolderId == null ? 0.35f : 1f);

        long stored = 0;
        int encrypted = 0;
        for (VaultItem item : allItems) {
            stored += item.storedSize();
            if (item.encrypted()) {
                encrypted++;
            }
        }
        if (!hasVault) {
            stats.setText("No vault configured");
        } else if (allItems.isEmpty() && allFolders.isEmpty()) {
            stats.setText("No files cached yet \u00b7 add one with Upload files");
        } else {
            stats.setText(allItems.size() + " files \u00b7 " + allFolders.size() + " folders \u00b7 "
                    + Format.bytes(stored) + " stored \u00b7 " + encrypted + " encrypted");
        }

        String warn = null;
        if (!skipped.isEmpty()) {
            warn = skipped.size() + " invalid entr" + (skipped.size() == 1 ? "y" : "ies")
                    + " skipped: " + skipped.get(0);
        } else if (tokenMissingError != null) {
            warn = tokenMissingError;
        } else if (refreshError != null && (!allItems.isEmpty() || !allFolders.isEmpty())) {
            warn = "Offline \u2014 showing cached library. " + refreshError;
        }
        if (warn != null) {
            warning.setText(warn);
            warning.setVisibility(View.VISIBLE);
        } else {
            warning.setVisibility(View.GONE);
        }

        boolean showEmpty = rows.isEmpty();
        emptyView.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        list.setVisibility(showEmpty ? View.GONE : View.VISIBLE);
        swipe.setVisibility(showEmpty ? View.GONE : View.VISIBLE);
        swipe.setRefreshing(false);
        if (!showEmpty) {
            emptyMode = "none";
            return;
        }
        boolean rootHasNothing = allItems.isEmpty() && allFolders.isEmpty();
        if (!hasVault) {
            emptyMode = "onboarding";
            emptyIcon.setImageResource(R.drawable.ic_storage);
            emptyTitle.setText(R.string.library_empty_onboarding_title);
            emptyBody.setText(R.string.library_empty_onboarding_body);
            emptyAction.setText(R.string.library_empty_onboarding_action);
            emptySecondary.setText(R.string.library_empty_onboarding_secondary);
            emptySecondary.setVisibility(View.VISIBLE);
        } else if (tokenMissingError != null && rootHasNothing) {
            emptyMode = "edit_vault";
            emptyIcon.setImageResource(R.drawable.ic_warning);
            emptyTitle.setText("Access token missing");
            emptyBody.setText(tokenMissingError);
            emptyAction.setText("Edit vault");
            emptySecondary.setText("Retry");
            emptySecondary.setVisibility(View.VISIBLE);
        } else if (refreshError != null && rootHasNothing) {
            emptyMode = "retry";
            emptyIcon.setImageResource(R.drawable.ic_warning);
            emptyTitle.setText(R.string.library_error_title);
            emptyBody.setText(refreshError);
            emptyAction.setText(R.string.library_retry);
            emptySecondary.setVisibility(View.GONE);
        } else if (!needle.isEmpty()) {
            emptyMode = "clear_search";
            emptyIcon.setImageResource(R.drawable.ic_search);
            emptyTitle.setText("No matches in this folder");
            emptyBody.setText("Nothing here matches \"" + query + "\".");
            emptyAction.setText("Clear search");
            emptySecondary.setVisibility(View.GONE);
        } else if (currentFolderId != null) {
            emptyMode = "empty_folder";
            emptyIcon.setImageResource(R.drawable.ic_folder_open);
            emptyTitle.setText("This folder is empty");
            emptyBody.setText("Upload files, upload a folder, or create a subfolder here. "
                    + "Files uploaded in another folder are not shown.");
            emptyAction.setText("Upload files");
            emptySecondary.setText("New folder");
            emptySecondary.setVisibility(View.VISIBLE);
        } else {
            emptyMode = "empty_root";
            emptyIcon.setImageResource(R.drawable.ic_file);
            emptyTitle.setText(R.string.library_empty_title);
            emptyBody.setText(R.string.library_empty_body);
            emptyAction.setText(R.string.library_empty_action);
            emptySecondary.setText("Upload folder");
            emptySecondary.setVisibility(View.VISIBLE);
        }
    }

    private static boolean equalsNullable(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private void onEmptyAction() {
        switch (emptyMode) {
            case "onboarding":
                host.openVaultEdit(0, true);
                break;
            case "edit_vault":
                if (activeVault != null) {
                    host.openVaultEdit(activeVault.id, false);
                }
                break;
            case "retry":
                load(true);
                break;
            case "clear_search":
                search.setText("");
                break;
            case "empty_folder":
                host.launchDocumentPicker(currentFolderId, currentFolderPath());
                break;
            default:
                host.launchDocumentPicker(currentFolderId, currentFolderPath());
                break;
        }
    }

    private void onEmptySecondary() {
        switch (emptyMode) {
            case "onboarding":
                host.showInfo(host.context().getString(R.string.library_how_it_works_title),
                        host.context().getString(R.string.library_how_it_works_body));
                break;
            case "edit_vault":
                load(true);
                break;
            case "empty_folder":
                promptNewFolder();
                break;
            case "empty_root":
                host.launchFolderUpload(currentFolderId, currentFolderPath());
                break;
            default:
                load(true);
                break;
        }
    }

    private void showVaultChooser() {
        final List<SavedVault> vaults = graph.repository().listVaults();
        if (vaults.isEmpty()) {
            host.openVaultEdit(0, true);
            return;
        }
        List<String> labels = new ArrayList<>();
        for (SavedVault v : vaults) {
            labels.add(v.label + "  \u2014  " + v.fullName() + " @ " + v.branch);
        }
        labels.add(host.context().getString(R.string.library_switch_add));
        labels.add(host.context().getString(R.string.library_switch_edit));
        new AlertDialog.Builder(host.context())
                .setTitle(R.string.library_switch_title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which < vaults.size()) {
                        if (graph.repository().activeVault() == null
                                || graph.repository().activeVault().id != vaults.get(which).id) {
                            currentFolderId = null;
                        }
                        graph.repository().setActiveVault(vaults.get(which).id);
                        load(true);
                    } else if (which == vaults.size()) {
                        host.openVaultEdit(0, false);
                    } else {
                        SavedVault cur = graph.repository().activeVault();
                        if (cur != null) {
                            host.openVaultEdit(cur.id, false);
                        }
                    }
                })
                .setNegativeButton(R.string.library_switch_cancel, null)
                .show();
    }

    private void showSortChooser() {
        String[] labels = {"Newest first", "Name (A\u2013Z)", "Largest first"};
        int checked = graph.settings().sortMode();
        new AlertDialog.Builder(host.context())
                .setTitle("Sort files")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    graph.settings().setSortMode(which);
                    dialog.dismiss();
                    applyFilterAndRender();
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void showBreadcrumbJump() {
        final Map<FileId, VaultFolder> map = folderMap();
        final List<VaultFolder> path = currentPath(map);
        List<String> labels = new ArrayList<>();
        labels.add("Root");
        for (VaultFolder f : path) {
            labels.add(f.name());
        }
        int checked = currentFolderId == null ? 0 : path.size();
        new AlertDialog.Builder(host.context())
                .setTitle("Jump to folder")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked,
                        (dialog, which) -> {
                            currentFolderId = which == 0 ? null : path.get(which - 1).id();
                            dialog.dismiss();
                            search.setText("");
                            applyFilterAndRender();
                        })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    // ------------------------------------------------------------ folder actions

    private interface NameCallback {
        void onName(String name);
    }

    private void promptText(String title, String message, String initial, String positive,
                            NameCallback callback) {
        View view = LayoutInflater.from(host.context())
                .inflate(R.layout.dialog_text_input, null);
        TextView titleView = view.findViewById(R.id.input_dialog_title);
        TextView messageView = view.findViewById(R.id.input_dialog_message);
        final EditText field = view.findViewById(R.id.input_dialog_field);
        final TextView error = view.findViewById(R.id.input_dialog_error);
        titleView.setText(title);
        if (message != null && !message.isEmpty()) {
            messageView.setText(message);
            messageView.setVisibility(View.VISIBLE);
        }
        field.setHint("Folder name");
        field.setText(initial == null ? "" : initial);
        field.setSelection(field.getText().length());
        final AlertDialog dialog = new AlertDialog.Builder(host.context())
                .setView(view)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(positive, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = field.getText().toString().trim();
                    if (raw.isEmpty()) {
                        error.setText("Folder name is required");
                        error.setVisibility(View.VISIBLE);
                        return;
                    }
                    if (raw.length() > 120) {
                        error.setText("Folder name is too long (max 120 characters)");
                        error.setVisibility(View.VISIBLE);
                        return;
                    }
                    if (raw.contains("/") || raw.contains("\\")) {
                        error.setText("Folder name must not contain / or \\");
                        error.setVisibility(View.VISIBLE);
                        return;
                    }
                    error.setVisibility(View.GONE);
                    dialog.dismiss();
                    callback.onName(raw);
                }));
        dialog.show();
    }

    private String requireToken() {
        if (activeVault == null) {
            host.toast("Add a vault first");
            return null;
        }
        String token = graph.repository().getToken(activeVault.id);
        if (token == null || token.isEmpty()) {
            host.showInfo("No saved token", "Edit this vault and save an access token first.");
            return null;
        }
        return token;
    }

    private void promptNewFolder() {
        if (activeVault == null) {
            host.openVaultEdit(0, true);
            return;
        }
        final SavedVault vault = activeVault;
        final String token = requireToken();
        if (token == null) {
            return;
        }
        promptText("New folder", "Created in " + folderPathLabel(currentPath(folderMap()))
                        + " and committed atomically to GitHub.", "", "Create", name -> {
            final FileId parent = currentFolderId;
            graph.io().execute(() -> {
                try {
                    graph.repository().createFolder(vault, token, parent, name);
                    graph.post(() -> {
                        host.toast("Folder created");
                        load(true);
                    });
                } catch (final Throwable t) {
                    graph.post(() -> host.showInfo("Could not create folder",
                            ErrorMessages.describe(t)));
                }
            });
        });
    }

    private void showFolderMenu(final VaultFolder folder) {
        final String[] options = {"Open", "Rename", "Move to\u2026", "Download folder",
                "Delete folder"};
        new AlertDialog.Builder(host.context())
                .setTitle(folder.name())
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            openFolder(folder);
                            break;
                        case 1:
                            promptRenameFolder(folder);
                            break;
                        case 2:
                            showMoveTargetPicker(folder, null);
                            break;
                        case 3:
                            host.launchFolderDownload(folder.id().toString());
                            break;
                        case 4:
                            confirmDeleteFolder(folder);
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void showItemMenu(final VaultItem item) {
        final String[] options = {"Open", "Move to\u2026", "Delete file"};
        new AlertDialog.Builder(host.context())
                .setTitle(item.name())
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            host.openItemDetail(item.fileId().toString());
                            break;
                        case 1:
                            showMoveTargetPicker(null, item);
                            break;
                        case 2:
                            confirmDeleteItem(item);
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void openFolder(VaultFolder folder) {
        currentFolderId = folder.id();
        search.setText("");
        list.scrollToPosition(0);
        applyFilterAndRender();
    }

    private void promptRenameFolder(final VaultFolder folder) {
        final SavedVault vault = activeVault;
        final String token = requireToken();
        if (token == null) {
            return;
        }
        promptText("Rename folder", null, folder.name(), "Rename", name -> graph.io().execute(
                () -> {
                    try {
                        graph.repository().renameFolder(vault, token, folder.id(), name);
                        graph.post(() -> {
                            host.toast("Folder renamed");
                            load(true);
                        });
                    } catch (final Throwable t) {
                        graph.post(() -> host.showInfo("Could not rename folder",
                                ErrorMessages.describe(t)));
                    }
                }));
    }

    private static final class MoveTarget {
        final FileId id;
        final String label;

        MoveTarget(FileId id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    /** Builds flattened tree-picker entries; excludes folder subtrees when moving a folder. */
    private List<MoveTarget> buildMoveTargets(Set<FileId> excluded) {
        Map<FileId, VaultFolder> map = folderMap();
        Map<FileId, List<VaultFolder>> children = new HashMap<>();
        for (VaultFolder f : allFolders) {
            FileId p = effectiveParent(f, map);
            children.computeIfAbsent(p, k -> new ArrayList<>()).add(f);
        }
        for (List<VaultFolder> list : children.values()) {
            list.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        }
        List<MoveTarget> out = new ArrayList<>();
        out.add(new MoveTarget(null, "Root"));
        Set<FileId> visited = new HashSet<>();
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        addChildren(stack, children.get(null), 1);
        while (!stack.isEmpty()) {
            Object[] item = stack.pop();
            VaultFolder f = (VaultFolder) item[0];
            int depth = (Integer) item[1];
            if (!visited.add(f.id()) || (excluded != null && excluded.contains(f.id()))) {
                continue;
            }
            StringBuilder label = new StringBuilder();
            for (int i = 1; i < depth; i++) {
                label.append("   ");
            }
            label.append(f.name());
            out.add(new MoveTarget(f.id(), label.toString()));
            // Push children in reverse order so they pop in sorted order.
            List<VaultFolder> kids = children.get(f.id());
            if (kids != null) {
                for (int i = kids.size() - 1; i >= 0; i--) {
                    stack.push(new Object[] {kids.get(i), depth + 1});
                }
            }
        }
        // Include orphan folders reachable only by cycle as root children if not visited.
        return out;
    }

    private static void addChildren(ArrayDeque<Object[]> stack, List<VaultFolder> list, int depth) {
        if (list == null) {
            return;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            stack.push(new Object[] {list.get(i), depth});
        }
    }

    private Set<FileId> subtreeOf(VaultFolder root) {
        Set<FileId> subtree = new HashSet<>();
        subtree.add(root.id());
        ArrayDeque<FileId> queue = new ArrayDeque<>();
        queue.add(root.id());
        while (!queue.isEmpty()) {
            FileId cur = queue.removeFirst();
            for (VaultFolder f : allFolders) {
                if (cur.equals(f.parentId()) && subtree.add(f.id())) {
                    queue.addLast(f.id());
                }
            }
        }
        return subtree;
    }

    /** When movingFolder != null we move that folder; otherwise move the item. */
    private void showMoveTargetPicker(final VaultFolder movingFolder, final VaultItem movingItem) {
        final SavedVault vault = activeVault;
        final String token = requireToken();
        if (token == null) {
            return;
        }
        Set<FileId> excluded = movingFolder == null ? null : subtreeOf(movingFolder);
        final List<MoveTarget> targets = buildMoveTargets(excluded);
        String[] labels = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            labels[i] = targets.get(i).label;
        }
        new AlertDialog.Builder(host.context())
                .setTitle(movingFolder != null ? "Move folder to\u2026" : "Move file to\u2026")
                .setItems(labels, (dialog, which) -> {
                    final FileId dest = targets.get(which).id;
                    graph.io().execute(() -> {
                        try {
                            if (movingFolder != null) {
                                graph.repository().moveFolder(vault, token, movingFolder.id(), dest);
                            } else {
                                graph.repository().moveItem(vault, token, movingItem.fileId(),
                                        dest);
                            }
                            graph.post(() -> {
                                host.toast(movingFolder != null ? "Folder moved" : "File moved");
                                load(true);
                            });
                        } catch (final Throwable t) {
                            graph.post(() -> host.showInfo("Move failed",
                                    ErrorMessages.describe(t)));
                        }
                    });
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void confirmDeleteFolder(final VaultFolder folder) {
        final SavedVault vault = activeVault;
        final String token = requireToken();
        if (token == null) {
            return;
        }
        final Set<FileId> subtree = subtreeOf(folder);
        final int subfolders = subtree.size() - 1;
        int itemCount = 0;
        for (VaultItem item : allItems) {
            if (item.folderId() != null && subtree.contains(item.folderId())) {
                itemCount++;
            }
        }
        final boolean recursive = subfolders > 0 || itemCount > 0;
        String message = recursive
                ? "Delete \"" + folder.name() + "\" and everything inside? This removes "
                + subfolders + " subfolder(s) and " + itemCount + " file(s) (manifests and all "
                + "chunks) from GitHub in one atomic commit."
                : "Delete the empty folder \"" + folder.name() + "\" from GitHub?";
        host.confirm("Delete folder?", message, () -> {
            final boolean inside = currentFolderId != null && subtree.contains(currentFolderId);
            if (inside) {
                currentFolderId = null;
            }
            graph.io().execute(() -> {
                try {
                    graph.repository().deleteFolder(vault, token, folder.id(), recursive);
                    graph.post(() -> {
                        host.toast("Folder deleted");
                        load(true);
                    });
                } catch (final Throwable t) {
                    graph.post(() -> host.showInfo("Delete folder failed",
                            ErrorMessages.describe(t)));
                }
            });
        });
    }

    private void confirmDeleteItem(final VaultItem item) {
        final SavedVault vault = activeVault;
        final String token = requireToken();
        if (token == null) {
            return;
        }
        host.confirm("Delete file?",
                "Delete \"" + item.name() + "\" and all its chunks from GitHub in one atomic "
                        + "commit? This cannot be undone.",
                () -> graph.io().execute(() -> {
                    try {
                        graph.repository().deleteItem(vault, token, item.fileId());
                        graph.post(() -> {
                            host.toast("File deleted");
                            load(true);
                        });
                    } catch (final Throwable t) {
                        graph.post(() -> host.showInfo("Delete failed",
                                ErrorMessages.describe(t)));
                    }
                }));
    }

    // --------------------------------------------------------------- adapter

    private final class LibraryAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int TYPE_FOLDER = 0;
        private static final int TYPE_FILE = 1;

        void submit(List<Row> newRows) {
            rows = newRows;
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).folder != null ? TYPE_FOLDER : TYPE_FILE;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_FOLDER) {
                return new FolderHolder(inflater.inflate(R.layout.folder_row, parent, false));
            }
            return new FileHolder(inflater.inflate(R.layout.item_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rows.get(position);
            if (holder instanceof FolderHolder) {
                FolderHolder h = (FolderHolder) holder;
                final VaultFolder folder = row.folder;
                h.name.setText(folder.name());
                h.meta.setText(row.childFolders + " folder" + (row.childFolders == 1 ? "" : "s")
                        + " \u00b7 " + row.childFiles + " file" + (row.childFiles == 1 ? "" : "s"));
                h.itemView.setContentDescription("Folder " + folder.name() + ", "
                        + row.childFiles + " files");
                h.itemView.setOnClickListener(v -> openFolder(folder));
                h.more.setOnClickListener(v -> showFolderMenu(folder));
            } else {
                FileHolder h = (FileHolder) holder;
                final VaultItem item = row.item;
                VaultManifest m = item.manifest();
                h.icon.setImageResource(Format.fileIcon(m.mime(), m.name()));
                h.icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        Format.fileTint(host.context(), m.mime(), m.name())));
                h.name.setText(m.name());
                h.meta.setText(Format.bytes(m.size()) + " \u00b7 " + m.chunkCount() + " chunk"
                        + (m.chunkCount() == 1 ? "" : "s") + " \u00b7 " + Format.date(m.createdAt()));
                h.lock.setVisibility(m.isEncrypted() ? View.VISIBLE : View.GONE);
                h.itemView.setContentDescription(m.name() + ", " + Format.bytes(m.size()) + ", "
                        + (m.isEncrypted() ? "encrypted" : "not encrypted"));
                h.itemView.setOnClickListener(v -> host.openItemDetail(item.fileId().toString()));
                h.more.setOnClickListener(v -> showItemMenu(item));
            }
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }

    static final class FolderHolder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView meta;
        final ImageButton more;

        FolderHolder(View v) {
            super(v);
            name = v.findViewById(R.id.folder_name);
            meta = v.findViewById(R.id.folder_meta);
            more = v.findViewById(R.id.folder_more);
        }
    }

    static final class FileHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView meta;
        final ImageView lock;
        final ImageButton more;

        FileHolder(View v) {
            super(v);
            icon = v.findViewById(R.id.item_icon);
            name = v.findViewById(R.id.item_name);
            meta = v.findViewById(R.id.item_meta);
            lock = v.findViewById(R.id.item_lock);
            more = v.findViewById(R.id.item_more);
        }
    }
}
