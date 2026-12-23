package com.codyedwin.hubvault.ui;

import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.TextView;

import com.codyedwin.hubvault.BuildConfig;
import com.codyedwin.hubvault.R;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.VaultRepository;
import com.codyedwin.hubvault.transfer.TransferCoordinator;

import java.util.List;

/** Settings: chunk size, default encryption, remembered passphrase, token pointer, cache & about. */
public final class SettingsScreen extends BaseScreen {
    private TextView valueChunk;
    private CheckBox checkEncrypt;
    private TextView valueRemember;
    private Button btnClearRemember;
    private TextView valueTokens;
    private TextView valueVersion;
    private View rowChunk;
    private View rowEncrypt;
    private View rowTokens;
    private View rowCacheRefresh;
    private View rowClearCache;
    private Button btnSetRemember;

    public SettingsScreen(ScreenHost host) {
        super(host);
    }

    @Override
    public int bottomTab() {
        return 2;
    }

    @Override
    protected View build(LayoutInflater inflater, ViewGroup parent) {
        View v = inflater.inflate(R.layout.screen_settings, parent, false);
        valueChunk = v.findViewById(R.id.value_chunk_size);
        checkEncrypt = v.findViewById(R.id.check_default_encrypt);
        valueRemember = v.findViewById(R.id.value_remember_pass);
        btnClearRemember = v.findViewById(R.id.btn_clear_remember);
        btnSetRemember = v.findViewById(R.id.btn_set_remember);
        valueTokens = v.findViewById(R.id.value_tokens);
        valueVersion = v.findViewById(R.id.value_version);
        rowChunk = v.findViewById(R.id.row_chunk_size);
        rowEncrypt = v.findViewById(R.id.row_default_encrypt);
        rowTokens = v.findViewById(R.id.row_tokens);
        rowCacheRefresh = v.findViewById(R.id.row_cache_refresh);
        rowClearCache = v.findViewById(R.id.row_clear_cache);

        host.setTopBar(host.context().getString(R.string.title_settings),
                host.context().getString(R.string.subtitle_settings), false, 0, null);
        valueVersion.setText(host.context().getString(R.string.settings_about_value,
                BuildConfig.VERSION_NAME));

        rowChunk.setOnClickListener(x -> chooseChunkSize());
        rowEncrypt.setOnClickListener(x -> toggleDefaultEncrypt());
        rowTokens.setOnClickListener(x -> showTokenOptions());
        rowCacheRefresh.setOnClickListener(x -> refreshCache());
        rowClearCache.setOnClickListener(x -> confirmClearCache());
        btnSetRemember.setOnClickListener(x -> promptSetRemembered());
        btnClearRemember.setOnClickListener(x -> confirmClearRemembered());
        return v;
    }

    @Override
    public void onResume() {
        refreshValues();
    }

    private void refreshValues() {
        valueChunk.setText(ChunkSize.label(graph.settings().chunkSize()));
        checkEncrypt.setChecked(graph.settings().defaultEncryption());
        boolean remembered = graph.repository().hasRememberedPassphrase();
        valueRemember.setText(remembered ? R.string.settings_remember_set_value
                : R.string.settings_remember_not_set);
        btnClearRemember.setVisibility(remembered ? View.VISIBLE : View.GONE);
        valueTokens.setText(host.context().getString(R.string.settings_tokens_value,
                graph.repository().vaultsWithTokens()));
    }

    private void chooseChunkSize() {
        final int[] options = ChunkSize.OPTIONS;
        String[] labels = new String[options.length];
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = ChunkSize.label(options[i]) + " \u00b7 " + ChunkSize.describe(options[i])
                    + (options[i] == ChunkSize.DEFAULT ? " (default)" : "");
            if (options[i] == graph.settings().chunkSize()) {
                checked = i;
            }
        }
        new AlertDialog.Builder(host.context())
                .setTitle(R.string.settings_chunk_dialog)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    graph.settings().setChunkSize(options[which]);
                    dialog.dismiss();
                    refreshValues();
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void toggleDefaultEncrypt() {
        graph.settings().setDefaultEncryption(!graph.settings().defaultEncryption());
        refreshValues();
    }

    private void promptSetRemembered() {
        host.promptPassphrase(host.context().getString(R.string.settings_set_pass_title),
                host.context().getString(R.string.settings_set_pass_message), true, true,
                (passphrase, remember) -> {
                    if (remember) {
                        host.toast(host.context().getString(R.string.settings_remember_saved));
                    }
                    refreshValues();
                });
    }

    private void confirmClearRemembered() {
        host.confirm(host.context().getString(R.string.settings_remember_clear),
                "The Keystore-wrapped passphrase is removed from this device. Encrypted files "
                        + "in GitHub are unchanged and still need the passphrase you type.",
                () -> {
                    graph.repository().clearRememberedPassphrase();
                    host.toast(host.context().getString(R.string.settings_remember_cleared));
                    refreshValues();
                });
    }

    private void showTokenOptions() {
        String[] options = {
                host.context().getString(R.string.settings_tokens_manage),
                host.context().getString(R.string.settings_tokens_clear_active)
        };
        new AlertDialog.Builder(host.context())
                .setTitle(R.string.settings_tokens_dialog)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        host.showLibraryTab();
                    } else {
                        confirmClearActiveToken();
                    }
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    private void confirmClearActiveToken() {
        final SavedVault active = graph.repository().activeVault();
        if (active == null) {
            host.toast(host.context().getString(R.string.settings_no_vault));
            return;
        }
        host.confirm(host.context().getString(R.string.settings_tokens_clear_title),
                host.context().getString(R.string.settings_tokens_clear_body) + "\n\n"
                        + active.label + " \u2014 " + active.fullName(),
                () -> {
                    graph.repository().clearToken(active.id);
                    host.toast(host.context().getString(R.string.settings_tokens_cleared));
                    refreshValues();
                });
    }

    private void refreshCache() {
        final SavedVault active = graph.repository().activeVault();
        if (active == null) {
            host.toast(host.context().getString(R.string.settings_no_vault));
            return;
        }
        final String token = graph.repository().getToken(active.id);
        if (token == null || token.isEmpty()) {
            host.toast(host.context().getString(R.string.settings_no_token));
            return;
        }
        host.toast(host.context().getString(R.string.settings_cache_refreshing));
        graph.io().execute(() -> {
            try {
                VaultRepository.RefreshResult result = graph.repository().refreshLibrary(active,
                        token);
                graph.post(() -> host.toast(host.context().getString(
                        R.string.settings_cache_refreshed, result.items.size())));
            } catch (final Throwable t) {
                graph.post(() -> host.showInfo("Refresh failed", ErrorMessages.describe(t)));
            }
        });
    }

    private void confirmClearCache() {
        final SavedVault active = graph.repository().activeVault();
        if (active == null) {
            host.toast(host.context().getString(R.string.settings_no_vault));
            return;
        }
        host.confirm(host.context().getString(R.string.settings_cache_clear_confirm_title),
                host.context().getString(R.string.settings_cache_clear_confirm_body), () -> {
                    graph.repository().clearLibraryCache(active.id);
                    host.toast(host.context().getString(R.string.settings_cache_cleared));
                });
    }
}
