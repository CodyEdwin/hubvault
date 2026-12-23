package com.codyedwin.hubvault.data;

import com.codyedwin.hubvault.core.github.GitHubRestClient;
import com.codyedwin.hubvault.core.github.RepoInfo;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.CancellationToken;
import com.codyedwin.hubvault.core.vault.FolderDeleteResult;
import com.codyedwin.hubvault.core.vault.VaultContents;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.LibraryListing;
import com.codyedwin.hubvault.core.vault.TransferListener;
import com.codyedwin.hubvault.core.vault.VaultContext;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.core.vault.VaultService;
import com.codyedwin.hubvault.core.vault.VerificationReport;
import com.codyedwin.hubvault.security.TokenStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * App-side repository facade: vault CRUD with Keystore tokens, library cache
 * refresh, verify/delete helpers and passphrase storage. Protocol and crypto
 * stay in :core; this class only coordinates storage and networking.
 */
public final class VaultRepository {
    public static final class RefreshResult {
        public final List<VaultItem> items;
        public final List<VaultFolder> folders;
        public final List<String> skipped;

        RefreshResult(List<VaultItem> items, List<VaultFolder> folders, List<String> skipped) {
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
            this.folders = Collections.unmodifiableList(new ArrayList<>(folders));
            this.skipped = Collections.unmodifiableList(new ArrayList<>(skipped));
        }
    }

    private final VaultDatabase db;
    private final TokenStore tokens;
    private final SettingsStore settings;

    public VaultRepository(VaultDatabase db, TokenStore tokens, SettingsStore settings) {
        this.db = db;
        this.tokens = tokens;
        this.settings = settings;
    }

    public VaultDatabase database() {
        return db;
    }

    public TokenStore tokens() {
        return tokens;
    }

    public SettingsStore settings() {
        return settings;
    }

    // ------------------------------------------------------------------ vaults

    public List<SavedVault> listVaults() {
        return db.listVaults();
    }

    public SavedVault getVault(long id) {
        return db.getVault(id);
    }

    /** Returns the active vault (persisting the first vault as active if needed). */
    public SavedVault activeVault() {
        long id = settings.activeVaultId();
        SavedVault vault = id > 0 ? db.getVault(id) : null;
        if (vault != null) {
            return vault;
        }
        List<SavedVault> all = db.listVaults();
        if (all.isEmpty()) {
            return null;
        }
        vault = all.get(0);
        settings.setActiveVaultId(vault.id);
        return vault;
    }

    public void setActiveVault(long id) {
        settings.setActiveVaultId(id);
    }

    /** Validates coordinates and token against GitHub; throws typed exceptions on failure. */
    public RepoInfo validateVault(String label, String owner, String repo, String branch,
                                  String prefix, String token) {
        VaultRef ref = VaultRef.of(label, owner, repo, branch, prefix);
        VaultContext ctx = new VaultContext(ref, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).checkRepository(ctx);
        }
    }

    /** Creates a private repository under the token's account. */
    public RepoInfo createPrivateRepository(String token, String name, String description) {
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return client.createPrivateRepo(name, description);
        }
    }

    /**
     * Saves a vault. {@code newToken} may be null to keep the existing stored
     * token when editing; a non-empty token replaces it (Keystore-wrapped).
     */
    public SavedVault saveVault(long existingId, String label, String owner, String repo,
                                String branch, String prefix, String newToken) {
        VaultRef ref = VaultRef.of(label, owner, repo, branch, prefix);
        long now = System.currentTimeMillis();
        if (existingId > 0) {
            SavedVault old = db.getVault(existingId);
            if (old == null) {
                throw new IllegalArgumentException("Vault no longer exists");
            }
            SavedVault updated = new SavedVault(existingId, ref.label(), ref.owner(), ref.repo(),
                    ref.branch(), ref.prefix(), old.createdAt, now);
            if (newToken != null && !newToken.trim().isEmpty()) {
                if (!tokens.saveToken(existingId, newToken)) {
                    throw new IllegalStateException("Android Keystore could not store the token");
                }
            }
            if (getToken(existingId) == null) {
                throw new IllegalArgumentException("An access token is required for this vault");
            }
            db.updateVault(updated);
            return updated;
        }
        if (newToken == null || newToken.trim().isEmpty()) {
            throw new IllegalArgumentException("An access token is required for a new vault");
        }
        SavedVault draft = new SavedVault(0, ref.label(), ref.owner(), ref.repo(), ref.branch(),
                ref.prefix(), now, now);
        long id = db.insertVault(draft);
        if (!tokens.saveToken(id, newToken)) {
            db.deleteVault(id);
            throw new IllegalStateException("Android Keystore could not store the token");
        }
        if (settings.activeVaultId() <= 0) {
            settings.setActiveVaultId(id);
        }
        SavedVault saved = new SavedVault(id, ref.label(), ref.owner(), ref.repo(), ref.branch(),
                ref.prefix(), now, now);
        return saved;
    }

    public void deleteVault(long vaultId) {
        db.deleteVault(vaultId);
        tokens.clearToken(vaultId);
        if (settings.activeVaultId() == vaultId) {
            settings.setActiveVaultId(-1);
        }
    }

    public String getToken(long vaultId) {
        return tokens.getToken(vaultId);
    }

    public boolean hasToken(long vaultId) {
        return tokens.hasToken(vaultId);
    }

    public void clearToken(long vaultId) {
        tokens.clearToken(vaultId);
    }

    public int vaultsWithTokens() {
        int n = 0;
        for (SavedVault v : db.listVaults()) {
            if (tokens.hasToken(v.id)) {
                n++;
            }
        }
        return n;
    }

    public VaultContext contextFor(SavedVault vault, String token) {
        return new VaultContext(vault.toRef(), token);
    }

    // --------------------------------------------------------- remembered pass

    public boolean saveRememberedPassphrase(char[] passphrase) {
        if (passphrase == null || passphrase.length == 0) {
            return clearRememberedPassphrase();
        }
        return tokens.saveRememberedPassphrase(new String(passphrase));
    }

    public char[] getRememberedPassphrase() {
        String pass = tokens.getRememberedPassphrase();
        return pass == null || pass.isEmpty() ? null : pass.toCharArray();
    }

    public boolean hasRememberedPassphrase() {
        return tokens.hasRememberedPassphrase();
    }

    public boolean clearRememberedPassphrase() {
        tokens.clearRememberedPassphrase();
        settings.setRememberPassphrase(false);
        return true;
    }

    // ----------------------------------------------------------------- library

    /** Fetches files + folders from GitHub and replaces the offline cache. */
    public RefreshResult refreshLibrary(SavedVault vault, String token) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            VaultContents contents = new VaultService(client).contents(ctx);
            long now = System.currentTimeMillis();
            db.replaceItems(vault.id, contents.items(), now);
            db.replaceFolders(vault.id, contents.folders(), now);
            return new RefreshResult(contents.items(), contents.folders(), contents.skipped());
        }
    }

    /** Loads cached folder markers; never touches the network. */
    public List<VaultFolder> loadCachedFolders(SavedVault vault) {
        return db.listFolders(vault.id);
    }

    /** Loads cached items; never touches the network. */
    public List<VaultItem> loadCachedItems(SavedVault vault) {
        List<VaultItem> out = new ArrayList<>();
        VaultRef ref;
        try {
            ref = vault.toRef();
        } catch (RuntimeException e) {
            return out;
        }
        for (VaultDatabase.CachedItem c : db.listItems(vault.id)) {
            try {
                VaultManifest manifest = ManifestCodec.decode(c.manifestJson);
                if (!manifest.id().equals(c.fileId)) {
                    continue;
                }
                out.add(VaultItem.fromManifest(ref, manifest, c.manifestBlobSha));
            } catch (RuntimeException ignored) {
                // A corrupt cache row is simply skipped; a refresh replaces the cache.
            }
        }
        return out;
    }

    public VaultItem findCachedItem(SavedVault vault, String fileId) {
        if (fileId == null || fileId.isEmpty()) {
            return null;
        }
        for (VaultItem item : loadCachedItems(vault)) {
            if (item.fileId().toString().equals(fileId)) {
                return item;
            }
        }
        return null;
    }

    public void cacheItem(long vaultId, VaultItem item) {
        db.upsertItem(vaultId, item, System.currentTimeMillis());
    }

    public void deleteItem(SavedVault vault, String token, FileId fileId) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            new VaultService(client).delete(ctx, fileId);
        }
        db.deleteItem(vault.id, fileId.toString());
    }

    public VaultFolder createFolder(SavedVault vault, String token, FileId parentId, String name) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).createFolder(ctx, parentId, name);
        }
    }

    public VaultFolder renameFolder(SavedVault vault, String token, FileId folderId, String name) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).renameFolder(ctx, folderId, name);
        }
    }

    public VaultFolder moveFolder(SavedVault vault, String token, FileId folderId,
                                  FileId newParentId) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).moveFolder(ctx, folderId, newParentId);
        }
    }

    public FolderDeleteResult deleteFolder(SavedVault vault, String token, FileId folderId,
                                           boolean recursive) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).deleteFolder(ctx, folderId, recursive);
        }
    }

    public VaultItem moveItem(SavedVault vault, String token, FileId fileId, FileId folderId) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).moveItem(ctx, fileId, folderId);
        }
    }

    public VerificationReport verifyItem(SavedVault vault, String token, FileId fileId,
                                         char[] passphrase, TransferListener listener,
                                         CancellationToken cancel) {
        VaultContext ctx = contextFor(vault, token);
        try (GitHubRestClient client = new GitHubRestClient(token)) {
            return new VaultService(client).verify(ctx, fileId, passphrase, listener, cancel);
        }
    }

    public void clearLibraryCache(long vaultId) {
        db.clearItems(vaultId);
    }
}
