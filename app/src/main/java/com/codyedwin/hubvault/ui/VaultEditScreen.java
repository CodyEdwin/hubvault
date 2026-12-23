package com.codyedwin.hubvault.ui;

import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.github.RepoInfo;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;

/** Add/edit a vault: coordinates, masked token, validation, test connection and helpers. */
public final class VaultEditScreen extends BaseScreen {
    private final long vaultId;
    private final boolean onboarding;
    private SavedVault existing;
    private boolean hasSavedToken;
    private boolean working;

    private EditText label;
    private EditText owner;
    private EditText repo;
    private EditText branch;
    private EditText prefix;
    private EditText token;
    private TextView status;
    private Button btnTest;
    private Button btnCreateRepo;
    private Button btnSave;
    private Button btnClearToken;
    private Button btnDelete;

    public VaultEditScreen(ScreenHost host, long vaultId, boolean onboarding) {
        super(host);
        this.vaultId = vaultId;
        this.onboarding = onboarding;
    }

    @Override
    protected View build(LayoutInflater inflater, ViewGroup parent) {
        View v = inflater.inflate(R.layout.screen_vault_edit, parent, false);
        label = v.findViewById(R.id.input_label);
        owner = v.findViewById(R.id.input_owner);
        repo = v.findViewById(R.id.input_repo);
        branch = v.findViewById(R.id.input_branch);
        prefix = v.findViewById(R.id.input_prefix);
        token = v.findViewById(R.id.input_token);
        status = v.findViewById(R.id.vault_status);
        btnTest = v.findViewById(R.id.btn_test);
        btnCreateRepo = v.findViewById(R.id.btn_create_repo);
        btnSave = v.findViewById(R.id.btn_save);
        btnClearToken = v.findViewById(R.id.btn_clear_token);
        btnDelete = v.findViewById(R.id.btn_delete_vault);

        boolean editing = vaultId > 0;
        existing = editing ? graph.repository().getVault(vaultId) : null;
        host.setTopBar(host.context().getString(
                        editing ? R.string.title_vault_edit : R.string.title_vault_new),
                host.context().getString(R.string.subtitle_vault), true, 0, null);

        if (editing && existing != null) {
            label.setText(existing.label);
            owner.setText(existing.owner);
            repo.setText(existing.repo);
            branch.setText(existing.branch);
            prefix.setText(existing.prefix);
            hasSavedToken = graph.repository().hasToken(existing.id);
            if (hasSavedToken) {
                token.setHint("Saved token \u2014 leave blank to keep");
            }
            btnClearToken.setVisibility(hasSavedToken ? View.VISIBLE : View.GONE);
            btnDelete.setVisibility(View.VISIBLE);
        } else {
            branch.setText("main");
            prefix.setText("hubvault");
            token.setHint(R.string.vault_hint_token);
        }

        btnTest.setOnClickListener(x -> testConnection());
        btnCreateRepo.setOnClickListener(x -> createPrivateRepo());
        btnSave.setOnClickListener(x -> saveVault());
        btnClearToken.setOnClickListener(x -> confirmClearToken());
        btnDelete.setOnClickListener(x -> confirmDeleteVault());
        return v;
    }

    private String chosenToken() {
        String typed = token.getText().toString().trim();
        if (!typed.isEmpty()) {
            return typed;
        }
        if (existing != null && hasSavedToken) {
            return graph.repository().getToken(existing.id);
        }
        return null;
    }

    private void setStatus(String message, boolean error) {
        status.setText(message);
        status.setTextColor(ContextCompat.getColor(host.context(),
                error ? R.color.red : R.color.green));
    }

    private void setStatusNeutral(String message) {
        status.setText(message);
        status.setTextColor(ContextCompat.getColor(host.context(), R.color.text_secondary));
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) host.context()
                .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        View focused = host.context() instanceof android.app.Activity
                ? ((android.app.Activity) host.context()).getCurrentFocus() : null;
        if (imm != null && focused != null) {
            imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
    }

    private void setWorking(boolean value) {
        working = value;
        btnTest.setEnabled(!value);
        btnCreateRepo.setEnabled(!value);
        btnSave.setEnabled(!value);
        btnClearToken.setEnabled(!value);
        btnDelete.setEnabled(!value);
    }

    private void testConnection() {
        if (working) {
            return;
        }
        hideKeyboard();
        final String lbl = label.getText().toString().trim();
        final String own = owner.getText().toString().trim();
        final String rep = repo.getText().toString().trim();
        final String br = branch.getText().toString().trim();
        final String pre = prefix.getText().toString().trim();
        final String tok = chosenToken();
        if (tok == null || tok.isEmpty()) {
            setStatus("Enter an access token first.", true);
            return;
        }
        setWorking(true);
        setStatusNeutral(host.context().getString(R.string.vault_testing));
        graph.io().execute(() -> {
            try {
                final RepoInfo info = graph.repository().validateVault(lbl, own, rep, br, pre, tok);
                graph.post(() -> {
                    setWorking(false);
                    setStatus(host.context().getString(R.string.vault_connected,
                            info.fullName(), info.defaultBranch()), false);
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    setWorking(false);
                    setStatus(ErrorMessages.describe(t), true);
                });
            }
        });
    }

    private void createPrivateRepo() {
        if (working) {
            return;
        }
        hideKeyboard();
        final String tok = chosenToken();
        if (tok == null || tok.isEmpty()) {
            setStatus("Enter an access token first.", true);
            return;
        }
        final String name = repo.getText().toString().trim();
        if (name.isEmpty()) {
            setStatus("Enter a repository name first (it will be created private).", true);
            return;
        }
        setWorking(true);
        setStatusNeutral(host.context().getString(R.string.vault_creating_repo));
        graph.io().execute(() -> {
            try {
                final RepoInfo info = graph.repository().createPrivateRepository(tok, name,
                        "HubVault encrypted chunk storage");
                graph.post(() -> {
                    setWorking(false);
                    owner.setText(info.owner());
                    repo.setText(info.name());
                    setStatus(host.context().getString(R.string.vault_repo_created,
                            info.fullName()), false);
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    setWorking(false);
                    setStatus(ErrorMessages.describe(t), true);
                });
            }
        });
    }

    private void saveVault() {
        if (working) {
            return;
        }
        hideKeyboard();
        final String lbl = label.getText().toString().trim();
        final String own = owner.getText().toString().trim();
        final String rep = repo.getText().toString().trim();
        final String br = branch.getText().toString().trim();
        final String pre = prefix.getText().toString().trim();
        final String typed = token.getText().toString().trim();
        final String tok = chosenToken();
        if (tok == null || tok.isEmpty()) {
            setStatus("An access token is required.", true);
            return;
        }
        setWorking(true);
        setStatusNeutral(host.context().getString(R.string.vault_validating));
        final long editId = existing != null ? existing.id : 0L;
        graph.io().execute(() -> {
            try {
                graph.repository().validateVault(lbl, own, rep, br, pre, tok);
                final SavedVault saved = graph.repository().saveVault(editId, lbl, own, rep, br,
                        pre, typed.isEmpty() ? null : typed);
                graph.post(() -> {
                    setWorking(false);
                    host.toast(host.context().getString(R.string.vault_saved));
                    host.showLibraryTab();
                });
            } catch (final Throwable t) {
                graph.post(() -> {
                    setWorking(false);
                    setStatus(ErrorMessages.describe(t), true);
                });
            }
        });
    }

    private void confirmClearToken() {
        if (existing == null) {
            return;
        }
        new AlertDialog.Builder(host.context())
                .setTitle(R.string.vault_clear_token_title)
                .setMessage(R.string.vault_clear_token_body)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton("Clear token", (d, w) -> {
                    graph.repository().clearToken(existing.id);
                    hasSavedToken = false;
                    token.setText("");
                    token.setHint(R.string.vault_hint_token);
                    btnClearToken.setVisibility(View.GONE);
                    setStatus(host.context().getString(R.string.vault_token_cleared), false);
                })
                .show();
    }

    private void confirmDeleteVault() {
        if (existing == null) {
            return;
        }
        new AlertDialog.Builder(host.context())
                .setTitle(R.string.vault_delete_title)
                .setMessage(R.string.vault_delete_body)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.common_delete, (d, w) -> {
                    graph.repository().deleteVault(existing.id);
                    host.toast("Vault deleted");
                    host.showLibraryTab();
                })
                .show();
    }
}
