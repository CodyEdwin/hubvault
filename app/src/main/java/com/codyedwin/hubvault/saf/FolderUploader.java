package com.codyedwin.hubvault.saf;

import com.codyedwin.hubvault.AppGraph;
import com.codyedwin.hubvault.core.github.GitHubRestClient;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.vault.VaultContext;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.VaultService;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Imports a scanned SAF folder tree under a HubVault folder: recreates every
 * nested folder (including empty ones) and queues every file as a resumable
 * backend upload into its matching folder.
 */
public final class FolderUploader {
    public static final class Result {
        public final int foldersCreated;
        public final int queuedFiles;
        public final List<String> errors;

        Result(int foldersCreated, int queuedFiles, List<String> errors) {
            this.foldersCreated = foldersCreated;
            this.queuedFiles = queuedFiles;
            this.errors = errors;
        }
    }

    private FolderUploader() {}

    public static Result run(AppGraph graph, SavedVault vault, String token, FileId parentFolderId,
                             String parentFolderPath, FolderTree.Node root, int chunkSize,
                             boolean encrypt, char[] passphrase, ProgressCallback progress)
            throws Exception {
        ProgressCallback cb = progress == null ? ProgressCallback.NONE : progress;
        List<String> errors = new ArrayList<>();
        Map<FolderTree.Node, FileId> folderIds = new LinkedHashMap<>();
        Map<FolderTree.Node, String> pathLabels = new LinkedHashMap<>();
        int foldersCreated = 0;
        int totalFolders = countFolders(root);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            VaultService service = new VaultService(client);
            VaultContext ctx = graph.repository().contextFor(vault, token);
            String base = parentFolderPath == null || parentFolderPath.isEmpty() ? ""
                    : parentFolderPath + "/";
            cb.onProgress("Creating folder " + root.name + " (1 of " + totalFolders + ")");
            VaultFolder rootFolder = service.createFolder(ctx, parentFolderId, root.name);
            foldersCreated++;
            folderIds.put(root, rootFolder.id());
            pathLabels.put(root, base + rootFolder.name());
            ArrayDeque<FolderTree.Node> queue = new ArrayDeque<>();
            queue.add(root);
            while (!queue.isEmpty()) {
                FolderTree.Node node = queue.removeFirst();
                FileId nodeFolderId = folderIds.get(node);
                String nodePath = pathLabels.get(node);
                for (FolderTree.Node child : node.folders) {
                    cb.onProgress("Creating folder " + (foldersCreated + 1) + " of "
                            + totalFolders + ": " + child.name);
                    VaultFolder created = service.createFolder(ctx, nodeFolderId, child.name);
                    foldersCreated++;
                    folderIds.put(child, created.id());
                    pathLabels.put(child, nodePath + "/" + created.name());
                    queue.addLast(child);
                }
            }
        }
        List<FolderTree.FileEntry> allFiles = new ArrayList<>();
        List<String> filePaths = new ArrayList<>();
        List<FileId> fileFolderIds = new ArrayList<>();
        ArrayDeque<FolderTree.Node> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            FolderTree.Node node = queue.removeFirst();
            for (FolderTree.FileEntry file : node.files) {
                allFiles.add(file);
                filePaths.add(pathLabels.get(node));
                fileFolderIds.add(folderIds.get(node));
            }
            queue.addAll(node.folders);
        }
        int queued = 0;
        for (int i = 0; i < allFiles.size(); i++) {
            FolderTree.FileEntry file = allFiles.get(i);
            cb.onProgress("Queuing file " + (i + 1) + " of " + allFiles.size() + ": "
                    + file.name);
            try {
                graph.coordinator().enqueueUpload(vault, file.uri, file.name, file.mime,
                        file.size, chunkSize, encrypt, encrypt ? passphrase : new char[0],
                        fileFolderIds.get(i), filePaths.get(i));
                queued++;
            } catch (Throwable t) {
                errors.add(file.name + ": " + ErrorMessages.describe(t));
            }
        }
        return new Result(foldersCreated, queued, errors);
    }

    private static int countFolders(FolderTree.Node node) {
        int n = 1;
        for (FolderTree.Node child : node.folders) {
            n += countFolders(child);
        }
        return n;
    }
}
