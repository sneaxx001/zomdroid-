package com.zomdroid.fragments;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.navigation.Navigation;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.zomdroid.InstallerService;
import com.zomdroid.R;
import com.zomdroid.databinding.FragmentMarketplaceBinding;
import com.zomdroid.databinding.ItemMarketplaceModBinding;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.mods.Marketplace;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * In-app mod marketplace. The catalog is filtered automatically by the
 * instance's game build (41 or 42), and installing a mod downloads any missing
 * dependencies first.
 */
public class MarketplaceFragment extends Fragment {
    private static final String ARG_INSTANCE_NAME = "instanceName";

    private FragmentMarketplaceBinding binding;
    private GameInstance instance;
    private List<Marketplace.ModEntry> catalog = new ArrayList<>();
    private Set<String> installedIds = new HashSet<>();
    private boolean installing;
    private boolean pendingCancel;

    private AlertDialog progressDialog;
    private TextView progressMessageTv;
    private ProgressBar progressBar;

    private InstallerService installerService;
    private boolean installerBound;
    private boolean bindRequested;

    private final Observer<InstallerService.TaskState> taskObserver =
            new Observer<InstallerService.TaskState>() {
                @Override
                public void onChanged(InstallerService.TaskState state) {
                    handleTaskState(state);
                }
            };

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            installerBound = true;
            bindRequested = false;
            if (binding == null || getView() == null) {
                Context ctx = getContext();
                if (ctx != null) ctx.unbindService(this);
                installerBound = false;
                return;
            }
            installerService = ((InstallerService.LocalBinder) service).getService();
            installerService.getTaskState().observe(getViewLifecycleOwner(), taskObserver);
            if (pendingCancel) {
                pendingCancel = false;
                installerService.cancelCurrentDownload();
            }
            InstallerService.TaskState current = installerService.getTaskState().getValue();
            if (current != null) {
                handleTaskState(current);
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            installerBound = false;
            bindRequested = false;
            installerService = null;
        }
    };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        binding = FragmentMarketplaceBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        String name = getArguments() == null ? null : getArguments().getString(ARG_INSTANCE_NAME);
        instance = name == null ? null : GameInstanceManager.requireSingleton().getInstanceByName(name);
        if (instance == null) {
            Navigation.findNavController(view).navigateUp();
            return;
        }

        String build = buildKey();
        binding.marketplaceInstanceTv.setText(instance.getName() + " • Build " + build);
        binding.marketplaceBuildHintTv.setText(getString(R.string.marketplace_build_hint, build));
        binding.marketplaceSearchEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                renderList();
            }
        });

        refreshInstalled();
        try {
            catalog = Marketplace.loadBundled(requireContext());
            renderList();
            fetchRemoteCatalog();
        } catch (Exception e) {
            binding.marketplaceStatusTv.setText(getString(R.string.marketplace_catalog_failed,
                    friendlyError(e)));
            binding.marketplaceStatusTv.setVisibility(View.VISIBLE);
        }
    }

    private String buildKey() {
        return instance != null && instance.isBuild42() ? "42" : "41";
    }

    private void fetchRemoteCatalog() {
        final Context app = requireContext().getApplicationContext();
        new Thread(() -> {
            try {
                List<Marketplace.ModEntry> remote = Marketplace.fetchRemote();
                if (remote.isEmpty() || !isAdded()) return;
                postUi(() -> {
                    if (binding == null || !isAdded()) return;
                    catalog = remote;
                    renderList();
                });
            } catch (Exception ignored) {
                // Keep the bundled catalog when the optional refresh fails.
            }
        }, "marketplace-catalog").start();
    }

    private void refreshInstalled() {
        if (instance != null) installedIds = Marketplace.installedModIds(instance);
    }

    private void renderList() {
        if (binding == null || instance == null) return;
        binding.marketplaceStatusTv.setVisibility(View.GONE);
        binding.marketplaceListLl.removeAllViews();

        String build = buildKey();
        String query = binding.marketplaceSearchEt.getText().toString().trim()
                .toLowerCase(Locale.ROOT);
        List<Marketplace.ModEntry> compatible = Marketplace.filterForInstance(catalog, instance);
        int shown = 0;
        for (Marketplace.ModEntry entry : compatible) {
            if (!query.isEmpty() && !matches(entry, query)) continue;
            ItemMarketplaceModBinding item = ItemMarketplaceModBinding.inflate(
                    getLayoutInflater(), binding.marketplaceListLl, false);
            item.marketplaceItemNameTv.setText(entry.displayName(requireContext()));
            item.marketplaceItemMetaTv.setText(buildMeta(entry));
            item.marketplaceItemBuildsTv.setText(buildsLabel(entry));
            item.marketplaceItemSummaryTv.setText(entry.displaySummary(requireContext()));

            List<String> deps = entry.requiresFor(build);
            if (!deps.isEmpty()) {
                List<String> depNames = new ArrayList<>();
                for (String dep : deps) {
                    depNames.add(Marketplace.displayNameForId(catalog, dep));
                }
                item.marketplaceItemDepsTv.setText(getString(R.string.marketplace_requires,
                        String.join(", ", depNames)));
                item.marketplaceItemDepsTv.setVisibility(View.VISIBLE);
            } else {
                item.marketplaceItemDepsTv.setVisibility(View.GONE);
            }

            if (Marketplace.isInstalled(entry, installedIds)) {
                item.marketplaceItemInstallMb.setText(R.string.marketplace_installed);
                item.marketplaceItemInstallMb.setEnabled(false);
            } else {
                item.marketplaceItemInstallMb.setText(R.string.marketplace_install);
                item.marketplaceItemInstallMb.setEnabled(!installing);
                item.marketplaceItemInstallMb.setOnClickListener(v -> startInstall(entry));
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(12);
            binding.marketplaceListLl.addView(item.getRoot(), params);
            shown++;
        }

        if (shown == 0) {
            binding.marketplaceEmptyTv.setText(query.isEmpty()
                    ? R.string.marketplace_empty : R.string.marketplace_search_empty);
            binding.marketplaceEmptyTv.setVisibility(View.VISIBLE);
        } else {
            binding.marketplaceEmptyTv.setVisibility(View.GONE);
        }
    }

    private boolean matches(Marketplace.ModEntry entry, String query) {
        if (entry.id.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.name != null && entry.name.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.nameAz != null && entry.nameAz.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.summary != null && entry.summary.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.summaryAz != null && entry.summaryAz.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.author != null && entry.author.toLowerCase(Locale.ROOT).contains(query)) return true;
        if (entry.aliases != null) {
            for (String alias : entry.aliases) {
                if (alias.toLowerCase(Locale.ROOT).contains(query)) return true;
            }
        }
        return false;
    }

    private String buildMeta(Marketplace.ModEntry entry) {
        String author = entry.author == null || entry.author.trim().isEmpty()
                ? entry.id : entry.author.trim();
        if (entry.license != null && !entry.license.trim().isEmpty()) {
            return getString(R.string.marketplace_meta, author, entry.license.trim());
        }
        return author;
    }

    private String buildsLabel(Marketplace.ModEntry entry) {
        return getString(R.string.marketplace_builds, String.join(", ", entry.builds));
    }

    private void startInstall(Marketplace.ModEntry entry) {
        if (installing || instance == null || binding == null) return;
        installing = true;
        pendingCancel = false;
        renderList();
        showProgressDialog(getString(R.string.dialog_title_marketplace_installing),
                getString(R.string.marketplace_downloading_mod, entry.displayName(requireContext())));
        Intent intent = new Intent(requireContext(), InstallerService.class);
        intent.putExtra(InstallerService.EXTRA_COMMAND,
                InstallerService.Task.INSTALL_MARKET_MOD.ordinal());
        intent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, instance.getName());
        intent.putExtra(InstallerService.EXTRA_MARKET_MOD_ID, entry.id);
        requireContext().startForegroundService(intent);
        bindServiceIfNeeded();
    }

    private void bindServiceIfNeeded() {
        if (installerBound || bindRequested) return;
        bindRequested = true;
        Context ctx = requireContext();
        ctx.bindService(new Intent(ctx, InstallerService.class), serviceConnection, 0);
    }

    private void unbindInstallerService() {
        if (installerBound) {
            if (installerService != null) {
                installerService.getTaskState().removeObserver(taskObserver);
            }
            Context ctx = getContext();
            if (ctx != null) ctx.unbindService(serviceConnection);
        }
        installerBound = false;
        bindRequested = false;
        installerService = null;
    }

    private void handleTaskState(InstallerService.TaskState state) {
        if (state == null || binding == null || !isAdded()) return;
        if (state.isFinished || state.isFinishedWithError) {
            boolean success = state.isFinished;
            String message = state.message;
            installing = false;
            pendingCancel = false;
            dismissProgressDialog();
            unbindInstallerService();
            Context ctx = getContext();
            if (ctx != null) ctx.stopService(new Intent(ctx, InstallerService.class));
            refreshInstalled();
            renderList();
            if (success) {
                if (message != null && !message.trim().isEmpty()) {
                    showMessage(getString(R.string.dialog_title_marketplace_installed), message);
                } else {
                    Toast.makeText(requireContext(), R.string.dialog_title_marketplace_installed,
                            Toast.LENGTH_SHORT).show();
                }
            } else {
                showMessage(getString(R.string.dialog_title_marketplace_failed),
                        message == null || message.trim().isEmpty() ? state.title : message);
            }
        } else if (progressDialog != null) {
            if (state.message != null && progressMessageTv != null) {
                progressMessageTv.setText(state.message);
            }
            if (progressBar != null) {
                if (state.progress >= 0) {
                    progressBar.setIndeterminate(false);
                    progressBar.setMax(state.progressMax > 0 ? state.progressMax : 100);
                    progressBar.setProgress(state.progress);
                } else {
                    progressBar.setIndeterminate(true);
                }
            }
        }
    }

    private void showProgressDialog(String title, String message) {
        if (!isAdded() || binding == null) return;
        dismissProgressDialog();
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        container.setPadding(padding, padding / 2, padding, 0);
        progressMessageTv = new TextView(requireContext());
        progressMessageTv.setText(message);
        container.addView(progressMessageTv);
        progressBar = new ProgressBar(requireContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = padding / 2;
        container.addView(progressBar, params);
        progressDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .create();
        progressDialog.show();
        Button cancel = progressDialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) {
            cancel.setOnClickListener(v -> {
                v.setEnabled(false);
                if (installerService != null) {
                    installerService.cancelCurrentDownload();
                } else {
                    pendingCancel = true;
                }
            });
        }
    }

    private void dismissProgressDialog() {
        if (progressDialog != null) {
            if (progressDialog.isShowing()) progressDialog.dismiss();
            progressDialog = null;
        }
        progressMessageTv = null;
        progressBar = null;
    }

    private void showMessage(String title, String message) {
        if (!isAdded()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .show();
    }

    private static String friendlyError(Exception e) {
        return e.getMessage() == null || e.getMessage().isEmpty() ? e.toString() : e.getMessage();
    }

    private void postUi(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }

    private int dp(int value) {
        return (int) (value * requireContext().getResources().getDisplayMetrics().density);
    }

    @Override
    public void onDestroyView() {
        dismissProgressDialog();
        unbindInstallerService();
        binding = null;
        super.onDestroyView();
    }
}
