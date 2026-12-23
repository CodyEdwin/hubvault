package com.codyedwin.hubvault.saf;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.codyedwin.hubvault.AppGraph;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.ItemNotFoundException;
import com.codyedwin.hubvault.core.vault.VaultException;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.VaultRepository;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recreates a HubVault folder tree inside a user-chosen SAF destination tree
 * and queues a verified download for every file inside it. Destination files
 * are created through {@link DocumentsContract#createDocument}; every queued
 * transfer is verified chunk-by-chunk and whole-file by VaultService.
 */
public final class FolderExporter {
    public static final class Result {
        public final int foldersCreated;
        public final int queuedFiles;
        public final List<String> warnings;

        Result(int foldersCreated, int queuedFiles, List<String> warnings) {
            this.foldersCreated = foldersCreated;
            this.queuedFiles = queuedFiles;
            this.warnings = warnings;
        }
    }

    private FolderExporter() {}

    public static Result run(Context context, AppGraph graph, SavedVault vault, String token,
                             FileId folderId, Uri destTreeUri, char[] passphrase,
                             ProgressCallback progress) throws Exception {
        ProgressCallback cb = progress == null ? ProgressCallback.NONE : progress;
        if (token == null || token.isEmpty()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "This vault has no saved token. Edit the vault to add one.");
        }
        if (destTreeUri == null) {
            throw new IOException("No destination folder was selected");
        }
        cb.onProgress("Refreshing folder contents\u2026");
        VaultRepository.RefreshResult fresh = graph.repository().refreshLibrary(vault, token);
        Map<FileId, VaultFolder> byId = new LinkedHashMap<>();
        for (VaultFolder f : fresh.folders) {
            byId.put(f.id(), f);
        }
        VaultFolder target = byId.get(folderId);
        if (target == null) {
            throw new ItemNotFoundException("Folder was not found in the repository");
        }
        // BFS over the target subtree (cycle-safe) to list folders in creation order.
        List<VaultFolder> order = new ArrayList<>();
        Map<FileId, List<VaultFolder>> children = new HashMap<>();
        for (VaultFolder f : fresh.folders) {
            children.computeIfAbsent(f.parentId(), k -> new ArrayList<>()).add(f);
        }
        ArrayDeque<VaultFolder> queue = new ArrayDeque<>();
        Set<FileId> seen = new HashSet<>();
        queue.add(target);
        seen.add(target.id());
        while (!queue.isEmpty()) {
            VaultFolder cur = queue.removeFirst();
            order.add(cur);
            for (VaultFolder child : children.getOrDefault(cur.id(),
                    new ArrayList<VaultFolder>())) {
                if (seen.add(child.id())) {
                    queue.addLast(child);
                }
            }
        }
        Set<FileId> subtree = new HashSet<>(seen);
        List<VaultItem> files = new ArrayList<>();
        boolean hasEncrypted = false;
        for (VaultItem item : fresh.items) {
            if (item.folderId() != null && subtree.contains(item.folderId())) {
                files.add(item);
                if (item.encrypted()) {
                    hasEncrypted = true;
                }
            }
        }
        if (hasEncrypted && (passphrase == null || passphrase.length == 0)) {
            throw new VaultException(VaultException.Code.ENCRYPTION,
                    "This folder contains encrypted files. Enter their passphrase to "
                            + "download the folder.");
        }
        ContentResolver resolver = context.getContentResolver();
        Uri treeDoc = DocumentsContract.buildDocumentUriUsingTree(destTreeUri,
                DocumentsContract.getTreeDocumentId(destTreeUri));
        List<String> warnings = new ArrayList<>();
        Map<FileId, Uri> dirUris = new HashMap<>();
        int foldersCreated = 0;
        int totalFolders = order.size();
        for (int i = 0; i < order.size(); i++) {
            VaultFolder folder = order.get(i);
            Uri parentDir;
            if (folder.id().equals(target.id())) {
                parentDir = treeDoc;
            } else {
                parentDir = dirUris.get(folder.parentId());
                if (parentDir == null) {
                    parentDir = dirUris.get(target.id());
                }
            }
            if (parentDir == null) {
                warnings.add("Skipped folder " + folder.name() + ": parent folder missing");
                continue;
            }
            cb.onProgress("Creating folder " + (i + 1) + " of " + totalFolders + ": "
                    + folder.name());
            Uri created = DocumentsContract.createDocument(resolver, parentDir,
                    DocumentsContract.Document.MIME_TYPE_DIR, folder.name());
            if (created == null) {
                throw new IOException("Could not create folder '" + folder.name()
                        + "' in the selected destination");
            }
            dirUris.put(folder.id(), created);
            foldersCreated++;
        }
        int queued = 0;
        for (int i = 0; i < files.size(); i++) {
            VaultItem item = files.get(i);
            cb.onProgress("Queuing file " + (i + 1) + " of " + files.size() + ": "
                    + item.name());
            Uri dirUri = dirUris.get(item.folderId());
            if (dirUri == null) {
                warnings.add("Skipped " + item.name() + ": no destination folder");
                continue;
            }
            Uri docUri = createFileDocument(resolver, dirUri, item.mime(),
                    FolderTree.sanitizeFileName(item.name()));
            if (docUri == null) {
                warnings.add("Skipped " + item.name() + ": destination provider refused the file");
                continue;
            }
            String pathLabel = relativePath(item.folderId(), byId);
            graph.coordinator().enqueueDownload(vault, item, docUri,
                    item.encrypted() ? passphrase : null, pathLabel);
            queued++;
        }
        return new Result(foldersCreated, queued, warnings);
    }

    private static Uri createFileDocument(ContentResolver resolver, Uri parentDir, String mime,
                                          String name) {
        String safeMime = mime == null || !mime.contains("/") ? "application/octet-stream"
                : mime;
        try {
            return DocumentsContract.createDocument(resolver, parentDir, safeMime, name);
        } catch (Exception e) {
            try {
                return DocumentsContract.createDocument(resolver, parentDir,
                        "application/octet-stream", name);
            } catch (Exception again) {
                return null;
            }
        }
    }

    private static String relativePath(FileId folderId, Map<FileId, VaultFolder> byId) {
        if (folderId == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        Set<FileId> seen = new HashSet<>();
        FileId cur = folderId;
        while (cur != null && seen.add(cur)) {
            VaultFolder f = byId.get(cur);
            if (f == null) {
                break;
            }
            parts.add(0, f.name());
            cur = f.parentId();
        }
        return String.join("/", parts);
    }
}
