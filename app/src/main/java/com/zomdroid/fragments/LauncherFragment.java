package com.zomdroid.fragments;

import static android.content.Context.MODE_PRIVATE;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.MenuHost;
import androidx.core.view.MenuProvider;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.zomdroid.AppStorage;
import com.zomdroid.C;
import com.zomdroid.FileUtils;
import com.zomdroid.GameActivity;
import com.zomdroid.InstallerService;
import com.zomdroid.R;

import com.zomdroid.databinding.FragmentLauncherBinding;
import com.zomdroid.databinding.TaskProgressDialogBinding;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.mods.ModPack;
import com.zomdroid.NetworkUtils;
import com.zomdroid.perf.PerformanceProfile;
import com.zomdroid.tools.InstanceBackup;
import com.zomdroid.tools.ModsDialog;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;

public class LauncherFragment extends Fragment {
    private static final String LOG_TAG = LauncherFragment.class.getName();
    private FragmentLauncherBinding binding;
    private RecyclerView.Adapter<?> adapter;
    private TaskProgressDialogBinding taskProgressDialogBinding;
    private BroadcastReceiver taskProgressReceiver;
    private AlertDialog taskProgressDialog;
    private boolean isInstallerServiceBound;
    private InstallerService installerService;
    private boolean launchInProgress;

    private final ServiceConnection installerServiceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName className, IBinder service) {
            InstallerService.LocalBinder binder = (InstallerService.LocalBinder) service;
            installerService = binder.getService();
            isInstallerServiceBound = true;

            handleTaskState(installerService.getTaskState().getValue());
            installerService.getTaskState().observe(LauncherFragment.this, this::handleTaskState);
        }

        @Override
        public void onServiceDisconnected(ComponentName arg0) {
            Log.e(LOG_TAG, "Connection to installer service has been lost");
            isInstallerServiceBound = false;
            installerService = null;
            taskProgressDialog.dismiss();
        }

        private void handleTaskState(InstallerService.TaskState state) {
            if (state == null)
                return;
            if (state.isFinished) {
                adapter.notifyDataSetChanged();
                updateEmptyState();
                if (state.message != null) {
                    showTaskFinishedDialog(state.title, state.message);
                } else {
                    taskProgressDialog.dismiss();
                }
                unbindInstallerService();
                requireContext().stopService(new Intent(requireContext(), InstallerService.class));
            } else if (state.isFinishedWithError) {
                adapter.notifyDataSetChanged();
                updateEmptyState();
                showTaskFinishedDialog(state.title, state.message);
                unbindInstallerService();
                requireContext().stopService(new Intent(requireContext(), InstallerService.class));
            } else {
                showTaskProgressDialog(state.title, state.message, state.progress, state.progressMax);
            }
        }
    };

    private ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (!isGranted) {
                    // Explain to user why we need the permission?
                }
            });

    private String pendingImportInstanceName;
    // Opens the system file picker directly in the device's Download folder
    // ("Mod əlavə et…" jumps there), and imports the chosen archive into the
    // instance automatically.
    private final ActivityResultLauncher<String[]> modZipLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument() {
                @NonNull
                @Override
                public Intent createIntent(@NonNull Context context, @NonNull String[] input) {
                    Intent intent = super.createIntent(context, input);
                    Uri downloadsUri = DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents", "primary:Download");
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, downloadsUri);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    return intent;
                }
            }, uri -> {
                if (uri == null || pendingImportInstanceName == null) return;
                Intent intent = new Intent(requireContext(), InstallerService.class);
                intent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.IMPORT_MOD_ZIP.ordinal());
                intent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, pendingImportInstanceName);
                intent.putExtra(InstallerService.EXTRA_MOD_ZIP_URI, uri);
                pendingImportInstanceName = null;
                requireContext().startForegroundService(intent);
            });

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentLauncherBinding.inflate(inflater, container, false);
        return binding.getRoot();

    }

    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View view = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.game_instance_item, parent, false);
                return new RecyclerView.ViewHolder(view) {
                };
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                GameInstance gameInstance = GameInstanceManager.requireSingleton().getInstances().get(position);
                View itemView = holder.itemView;

                TextView nameTv = itemView.findViewById(R.id.game_instance_item_name_tv);
                TextView statusTv = itemView.findViewById(R.id.game_instance_item_status_tv);
                ImageButton launchIb = itemView.findViewById(R.id.game_instance_item_launch_ib);
                ImageButton settingsIb = itemView.findViewById(R.id.game_instance_item_settings_ib);

                nameTv.setText(gameInstance.getName());

                if (!gameInstance.isInstallationFinished()) {
                    statusTv.setText(R.string.game_instance_status_installing);
                } else if (!gameInstance.hasGameFiles()) {
                    statusTv.setText(R.string.game_instance_status_broken);
                } else {
                    StringBuilder status = new StringBuilder(gameInstance.isBuild42() ? "Build 42" : "Build 41");
                    if (gameInstance.isBuild42() && ModPack.isZombieBuddyInstalled(gameInstance)) {
                        status.append(" • ZombieBuddy");
                    }
                    status.append(" • ").append(getString(R.string.game_instance_status_ready));
                    statusTv.setText(status);
                }
                launchIb.setAlpha(gameInstance.isInstallationFinished() ? 1f : 0.35f);

                launchIb.setOnClickListener(v -> {
                    if (!gameInstance.isInstallationFinished()) {
                        Toast.makeText(getContext(), R.string.installation_not_finished,
                                Toast.LENGTH_SHORT).show();
                        return;
                    } else if (!gameInstance.hasGameFiles()) {
                        new MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.dialog_title_game_files_missing)
                                .setMessage(R.string.game_files_missing)
                                .setCancelable(true)
                                .setPositiveButton(R.string.dialog_button_view_guide, (dialog, which) -> {
                                    Navigation.findNavController(v).navigate(R.id.guide_fragment);
                                })
                                .setNegativeButton(R.string.dialog_button_close, null)
                                .create()
                                .show();
                        return;
                    } else if (!gameInstance.hasFilesForLinux()) {
                        new MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.dialog_title_game_files_not_for_linux)
                                .setMessage(R.string.game_files_not_for_linux)
                                .setCancelable(true)
                                .setPositiveButton(R.string.dialog_button_view_guide, (dialog, which) -> {
                                    Navigation.findNavController(v).navigate(R.id.guide_fragment);
                                })
                                .setNegativeButton(R.string.dialog_button_close, null)
                                .create()
                                .show();
                        return;
                    }
                    boolean areDependenciesInstalled = requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE)
                            .getBoolean(C.shprefs.keys.ARE_DEPENDENCIES_INSTALLED, false);
                    if (!areDependenciesInstalled) {
                        Toast.makeText(getContext(), R.string.dependencies_not_installed,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (launchInProgress) return;
                    launchInProgress = true;
                    launchInstanceWithAutoBackup(gameInstance);
                });

                settingsIb.setOnClickListener(v -> {
                    PopupMenu popupMenu = new PopupMenu(requireContext(), v);
                    popupMenu.getMenuInflater().inflate(R.menu.menu_game_instance, popupMenu.getMenu());

                    popupMenu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
                        @Override
                        public boolean onMenuItemClick(MenuItem item) {
                            int itemId = item.getItemId();
                            if (itemId == R.id.action_game_instance_settings) {
                                Bundle args = new Bundle();
                                args.putString("instanceName", gameInstance.getName());
                                Navigation.findNavController(v).navigate(
                                        R.id.action_open_instance_settings_fragment, args);
                            } else if (itemId == R.id.action_game_instance_marketplace) {
                                Bundle args = new Bundle();
                                args.putString("instanceName", gameInstance.getName());
                                Navigation.findNavController(v).navigate(
                                        R.id.action_open_marketplace_fragment, args);
                            } else if (itemId == R.id.action_game_instance_manage_mods) {
                                ModsDialog.show(LauncherFragment.this, gameInstance,
                                        () -> adapter.notifyDataSetChanged());
                            } else if (itemId == R.id.action_game_instance_import_mod_url) {
                                ModsDialog.showAddFromLink(LauncherFragment.this, gameInstance);
                            } else if (itemId == R.id.action_game_instance_change_renderer) {
                                showInstanceRendererDialog(gameInstance);
                            } else if (itemId == R.id.action_game_instance_storage_info) {
                                showStorageDialog(gameInstance);
                            } else if (itemId == R.id.action_game_instance_install_mods) {
                                showInstallModsDialog(gameInstance);
                            } else if (itemId == R.id.action_game_instance_import_mod) {
                                pendingImportInstanceName = gameInstance.getName();
                                // Multiple MIME types keep .zip files selectable
                                // even when the browser saved them as octet-stream.
                                // The picker opens at Download via EXTRA_INITIAL_URI.
                                modZipLauncher.launch(new String[]{
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream"
                                });
                            } else if (itemId == R.id.action_game_instance_manage_storage) {
                                Uri folderUri = DocumentsContract.buildDocumentUri(C.STORAGE_PROVIDER_AUTHORITY, gameInstance.getHomePath());
                                Intent intent = new Intent();
                                intent.setAction(Intent.ACTION_VIEW);
                                intent.setDataAndType(folderUri, DocumentsContract.Document.MIME_TYPE_DIR);
                                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                Intent chooserIntent = Intent.createChooser(intent, null);
                                startActivity(chooserIntent);
                            } else if (itemId == R.id.action_game_instance_delete) {
                                new MaterialAlertDialogBuilder(requireContext())
                                        .setTitle(R.string.dialog_title_delete_game_instance)
                                        .setMessage(R.string.delete_game_instance)
                                        .setCancelable(true)
                                        .setPositiveButton(R.string.dialog_button_confirm, (dialog, which) -> {
                                            Intent gameInstallerIntent = new Intent(requireContext(), InstallerService.class);
                                            gameInstallerIntent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.DELETE_GAME_INSTANCE.ordinal());
                                            gameInstallerIntent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
                                            requireContext().startForegroundService(gameInstallerIntent);
                                        })
                                        .setNegativeButton(R.string.dialog_button_cancel, null)
                                        .create()
                                        .show();
                            }
                            return false;
                        }
                    });

                    popupMenu.show();
                });
            }

            @Override
            public int getItemCount() {
                return GameInstanceManager.requireSingleton().getInstances().size();
            }
        };
        binding.gameInstancesRv.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.gameInstancesRv.setAdapter(adapter);
        updateEmptyState();

        binding.launcherNewInstanceFab.setOnClickListener(v -> {
            Navigation.findNavController(v).navigate(R.id.new_game_instance_fragment);
        });

        binding.launcherNewInstanceFab.setOnApplyWindowInsetsListener((v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(WindowInsets.Type.systemBars());
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            int baseMargin = (int) (16 * requireContext().getResources().getDisplayMetrics().density);
            params.bottomMargin = baseMargin + insets.bottom;
            v.setLayoutParams(params);
            return windowInsets;
        });

        binding.gameInstancesRv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            private int initialBottomPadding = -1;

            @NonNull
            @Override
            public WindowInsets onApplyWindowInsets(@NonNull View v, @NonNull WindowInsets windowInsets) {
                if (initialBottomPadding < 0) initialBottomPadding = v.getPaddingBottom();
                Insets insets = windowInsets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(
                        v.getPaddingLeft(),
                        v.getPaddingTop(),
                        v.getPaddingRight(),
                        initialBottomPadding + insets.bottom
                );

                return windowInsets;
            }
        });

        MenuHost menuHost = requireActivity();
        menuHost.addMenuProvider(new MenuProvider() {
            @Override
            public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                menuInflater.inflate(R.menu.menu_launcher, menu);
            }

            @Override
            public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                if (menuItem.getItemId() == R.id.action_new_game_instance) {
                    Navigation.findNavController(view).navigate(R.id.new_game_instance_fragment);
                    return true;
                }
                return false;
            }
        }, getViewLifecycleOwner(), Lifecycle.State.RESUMED);

        taskProgressDialogBinding = TaskProgressDialogBinding.inflate(getLayoutInflater());

        taskProgressDialog = new MaterialAlertDialogBuilder(requireContext())
                .setView(taskProgressDialogBinding.getRoot())
                .setCancelable(false)
                .create();

        taskProgressDialogBinding.progressDialogOkMb.setOnClickListener(v -> {
            taskProgressDialog.dismiss();
            adapter.notifyDataSetChanged();
        });
        taskProgressDialogBinding.progressDialogCancelMb.setOnClickListener(v -> {
            if (installerService != null) installerService.cancelCurrentDownload();
        });

        taskProgressReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (action == null) return;
                if (action.equals(InstallerService.ACTION_STARTED)) {
                    bindInstallerService();
                }
            }
        };

        SharedPreferences prefs = requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(C.shprefs.keys.IS_LEGAL_NOTICE_ACCEPTED, false)) {
            showLegalNoticeDialog();
            requireActivity().findViewById(android.R.id.content).setVisibility(View.GONE);
        } else {
            updateDependencies();
        }

    }

    private LinearLayout modRow(LinearLayout container, String name) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView nameTv = new TextView(requireContext());
        nameTv.setText(name);
        nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(nameTv);
        container.addView(row);
        return row;
    }

    private SwitchMaterial rowSwitch(LinearLayout row, boolean checked) {
        SwitchMaterial toggle = new SwitchMaterial(requireContext());
        toggle.setChecked(checked);
        row.addView(toggle);
        return toggle;
    }

    private void showManageModsDialog(GameInstance gameInstance) {
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * requireContext().getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);
        boolean anyRow = false;
        if (!gameInstance.isBuild42()) {
            TextView noteTv = new TextView(requireContext());
            noteTv.setText(R.string.mods_require_b42);
            int notePad = (int) (8 * requireContext().getResources().getDisplayMetrics().density);
            noteTv.setPadding(0, 0, 0, notePad);
            container.addView(noteTv);
        }

        File zbJar = new File(gameInstance.getZombieBuddyJarPath());
        File zbDisabled = new File(gameInstance.getZombieBuddyJarPath() + ".disabled");
        if (zbJar.exists() || zbDisabled.exists()) {
            anyRow = true;
            LinearLayout row = modRow(container, "ZombieBuddy");
            SwitchMaterial toggle = rowSwitch(row, zbJar.exists());
            toggle.setOnCheckedChangeListener((button, isChecked) -> {
                File from = isChecked ? zbDisabled : zbJar;
                File to = isChecked ? zbJar : zbDisabled;
                //noinspection ResultOfMethodCallIgnored
                from.renameTo(to);
                adapter.notifyDataSetChanged();
            });
        }

        File modsDir = new File(gameInstance.getModsPath());
        File[] mods = modsDir.listFiles((dir, name) ->
                new File(dir, name).isDirectory() && !name.equals(".import_tmp"));
        if (mods != null) {
            Arrays.sort(mods, Comparator.comparing(File::getName));
            for (File modDir : mods) {
                anyRow = true;
                boolean disabled = modDir.getName().endsWith(".disabled");
                String display = disabled
                        ? modDir.getName().substring(0, modDir.getName().length() - ".disabled".length())
                        : modDir.getName();
                LinearLayout row = modRow(container, display);
                SwitchMaterial toggle = rowSwitch(row, !disabled);
                toggle.setOnCheckedChangeListener((button, isChecked) -> {
                    File target = new File(modsDir, display + (isChecked ? "" : ".disabled"));
                    //noinspection ResultOfMethodCallIgnored
                    modDir.renameTo(target);
                });
                ImageButton deleteIb = new ImageButton(requireContext());
                deleteIb.setImageResource(R.drawable.mt_icon_delete);
                deleteIb.setBackground(null);
                deleteIb.setContentDescription(getString(R.string.game_instance_delete));
                row.addView(deleteIb);
                deleteIb.setOnClickListener(v -> {
                    new MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.dialog_title_delete_mod)
                            .setMessage(getString(R.string.dialog_delete_mod_message, display))
                            .setPositiveButton(R.string.dialog_button_confirm, (d, w) -> {
                                FileUtils.deleteDirectory(modDir);
                                showManageModsDialog(gameInstance);
                            })
                            .setNegativeButton(R.string.dialog_button_cancel, null)
                            .show();
                });
            }
        }

        if (!anyRow) {
            TextView emptyTv = new TextView(requireContext());
            emptyTv.setText(R.string.mods_manage_empty);
            container.addView(emptyTv);
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.mods_manage_title)
                .setView(container)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .show();
    }

    private void showInstanceRendererDialog(GameInstance gameInstance) {
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * requireContext().getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);

        RadioGroup radioGroup = new RadioGroup(requireContext());
        String[] values = {null, "GL4ES", "ZINK_ZFA", "ZINK_OSMESA"};
        String[] labels = {getString(R.string.renderer_auto), "GL4ES", "ZINK_ZFA", "ZINK_OSMESA"};
        int checkedIndex = 0;
        for (int i = 0; i < values.length; i++) {
            RadioButton radioButton = new RadioButton(requireContext());
            radioButton.setId(View.generateViewId());
            radioButton.setText(labels[i]);
            radioButton.setTag(values[i]);
            radioGroup.addView(radioButton);
            if (Objects.equals(values[i], gameInstance.getRendererOverride())) {
                checkedIndex = i;
            }
        }
        radioGroup.check(radioGroup.getChildAt(checkedIndex).getId());
        container.addView(radioGroup);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.renderer_dialog_title)
                .setView(container)
                .setPositiveButton(R.string.dialog_button_confirm, (dialog, which) -> {
                    RadioButton checked = container.findViewById(radioGroup.getCheckedRadioButtonId());
                    String value = checked == null ? null : (String) checked.getTag();
                    gameInstance.setRendererOverride(value);
                    if (value != null && value.startsWith("ZINK")
                            && PerformanceProfile.isAdrenoDevice()) {
                        gameInstance.setVulkanDriverOverride("FREEDRENO");
                    } else {
                        gameInstance.setVulkanDriverOverride(null);
                    }
                    GameInstanceManager.requireSingleton().saveInstances();
                    adapter.notifyDataSetChanged();
                })
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show();
    }

    private static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return dir.length();
        long size = 0;
        for (File file : files) {
            size += file.isDirectory() ? dirSize(file) : file.length();
        }
        return size;
    }

    private static String formatSize(long bytes) {
        String[] units = {"B", "KB", "MB", "GB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    private void showStorageDialog(GameInstance gameInstance) {
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * requireContext().getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);

        TextView sizesTv = new TextView(requireContext());
        sizesTv.setText(R.string.storage_calculating);
        container.addView(sizesTv);

        MaterialButton clearCacheMb = new MaterialButton(requireContext());
        clearCacheMb.setText(R.string.storage_clear_cache);
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearParams.topMargin = padding / 2;
        clearCacheMb.setLayoutParams(clearParams);
        clearCacheMb.setOnClickListener(v -> {
            File cacheDir = new File(AppStorage.requireSingleton().getCachePath());
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File file : files) FileUtils.deleteDirectory(file);
            }
            Toast.makeText(requireContext(), R.string.storage_cache_cleared, Toast.LENGTH_SHORT).show();
        });
        container.addView(clearCacheMb);

        MaterialButton deleteDownloadsMb = new MaterialButton(requireContext());
        deleteDownloadsMb.setText(R.string.storage_delete_downloads);
        LinearLayout.LayoutParams downloadsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        downloadsParams.topMargin = padding / 4;
        deleteDownloadsMb.setLayoutParams(downloadsParams);
        deleteDownloadsMb.setOnClickListener(v -> {
            FileUtils.deleteDirectory(new File(gameInstance.getHomePath() + "/downloads"));
            Toast.makeText(requireContext(), R.string.storage_downloads_deleted, Toast.LENGTH_SHORT).show();
        });
        container.addView(deleteDownloadsMb);

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.storage_title)
                .setView(container)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .create();
        dialog.show();

        new Thread(() -> {
            long total = dirSize(new File(gameInstance.getHomePath()));
            long game = dirSize(new File(gameInstance.getGamePath()));
            long mods = dirSize(new File(gameInstance.getModsPath()));
            String text = getString(R.string.storage_total, formatSize(total)) + "\n"
                    + getString(R.string.storage_game, formatSize(game)) + "\n"
                    + getString(R.string.storage_mods, formatSize(mods));
            new Handler(Looper.getMainLooper()).post(() -> {
                if (dialog.isShowing()) sizesTv.setText(text);
            });
        }).start();
    }

    private void checkForUpdates() {
        if (!isAdded()) return;
        SharedPreferences prefs = requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE);
        long lastCheck = prefs.getLong(C.shprefs.keys.LAST_UPDATE_CHECK_TIME, 0);
        long now = System.currentTimeMillis();
        if (now - lastCheck < 24L * 60 * 60 * 1000) return;
        prefs.edit().putLong(C.shprefs.keys.LAST_UPDATE_CHECK_TIME, now).apply();

        String currentVersion = "";
        try {
            currentVersion = requireContext().getPackageManager()
                    .getPackageInfo(requireContext().getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        if (currentVersion == null) currentVersion = "";
        final String current = currentVersion;

        new Thread(() -> {
            String latest = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(
                        "https://api.github.com/repos/sneaxx001/zomdroid-/releases/latest").openConnection();
                connection.setRequestProperty("User-Agent", "ZomdroidLauncher");
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return;
                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        connection.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) body.append(line);
                }
                latest = new JSONObject(body.toString()).optString("tag_name", "")
                        .replaceFirst("^v", "").trim();
            } catch (Exception ignored) {
                return;
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (latest == null || latest.isEmpty() || !isNewerVersion(latest, current)) return;
            String dismissed = prefs.getString(C.shprefs.keys.DISMISSED_UPDATE_VERSION, "");
            if (latest.equals(dismissed)) return;
            final String latestVersion = latest;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!isAdded()) return;
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.update_available_title)
                        .setMessage(getString(R.string.update_available_message, latestVersion, current))
                        .setPositiveButton(R.string.update_now, (dialog, which) ->
                                startUpdateDownload(latestVersion))
                        .setNegativeButton(R.string.dialog_button_close, (dialog, which) ->
                                prefs.edit().putString(C.shprefs.keys.DISMISSED_UPDATE_VERSION,
                                        latestVersion).apply())
                        .show();
            });
        }).start();
    }

    private static boolean isNewerVersion(String latest, String current) {
        int[] latestParts = parseVersionParts(latest);
        int[] currentParts = parseVersionParts(current);
        int length = Math.max(latestParts.length, currentParts.length);
        for (int i = 0; i < length; i++) {
            int l = i < latestParts.length ? latestParts[i] : 0;
            int c = i < currentParts.length ? currentParts[i] : 0;
            if (l != c) return l > c;
        }
        return false;
    }

    /**
     * Runs the instance's automatic save backup off the UI thread, then starts the game.
     * Failures never block launch.
     */
    private void launchInstanceWithAutoBackup(GameInstance gameInstance) {
        Context appContext = requireContext().getApplicationContext();
        boolean shouldBackup = gameInstance.isAutoBackupEnabled()
                && InstanceBackup.hasAnyFile(InstanceBackup.savesDir(gameInstance));
        if (shouldBackup) {
            Toast.makeText(requireContext(), R.string.auto_backup_in_progress,
                    Toast.LENGTH_SHORT).show();
        }
        Runnable startGame = () -> new Handler(Looper.getMainLooper()).post(() -> {
            if (!isAdded()) {
                launchInProgress = false;
                return;
            }
            Intent intent = new Intent(appContext, GameActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            intent.putExtra(GameActivity.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
            appContext.startActivity(intent);
            requireActivity().finish();
        });
        if (!shouldBackup) {
            startGame.run();
            return;
        }
        new Thread(() -> {
            try {
                InstanceBackup.autoBackup(gameInstance);
            } catch (Exception e) {
                Log.w(LOG_TAG, "Automatic save backup failed; launching anyway", e);
            }
            startGame.run();
        }, "auto-save-backup").start();
    }

    /** Downloads the release APK in-app and hands it to the system package installer. */
    private void startUpdateDownload(String version) {
        if (!isAdded()) return;
        if (NetworkUtils.isWifiOnlyEnabled() && !NetworkUtils.isUnmetered(requireContext())) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.update_available_title)
                    .setMessage(R.string.wifi_only_blocked)
                    .setPositiveButton(R.string.dialog_button_ok, null)
                    .show();
            return;
        }
        File updatesDir = new File(requireContext().getCacheDir(), "updates");
        File apkFile = new File(updatesDir, "zomdroid-release-" + version + ".apk");
        File partFile = new File(apkFile.getAbsolutePath() + ".part");
        if (apkFile.isFile() && apkFile.length() > 0 && !partFile.exists()) {
            installUpdateApk(apkFile);
            return;
        }
        Context appContext = requireContext().getApplicationContext();
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);
        TextView statusTv = new TextView(requireContext());
        statusTv.setText(R.string.update_downloading);
        ProgressBar progressBar = new ProgressBar(requireContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progressParams.topMargin = padding / 2;
        container.addView(statusTv);
        container.addView(progressBar, progressParams);

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.update_downloading_title)
                .setView(container)
                .setCancelable(false)
                .create();
        dialog.show();

        String url = "https://github.com/sneaxx001/zomdroid-/releases/download/v" + version
                + "/zomdroid-release-" + version + ".apk";
        new Thread(() -> {
            try {
                FileUtils.downloadToFile(url, apkFile, (message, progress, progressMax) -> {
                    String label = progress < 0
                            ? appContext.getString(R.string.update_downloading)
                            : appContext.getString(R.string.update_downloading_progress, progress);
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (!dialog.isShowing()) return;
                        if (progress < 0) {
                            progressBar.setIndeterminate(true);
                        } else {
                            progressBar.setIndeterminate(false);
                            progressBar.setProgress(progress);
                        }
                        statusTv.setText(label);
                    });
                });
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (isAdded()) installUpdateApk(apkFile);
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "Update download failed", e);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    if (!isAdded()) return;
                    new MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.update_available_title)
                            .setMessage(getString(R.string.update_download_failed, e.toString()))
                            .setPositiveButton(R.string.dialog_button_ok, null)
                            .show();
                });
            }
        }, "update-download").start();
    }

    private void installUpdateApk(File apkFile) {
        if (!isAdded()) return;
        if (!requireContext().getPackageManager().canRequestPackageInstalls()) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.update_install_permission_title)
                    .setMessage(R.string.update_install_permission_message)
                    .setPositiveButton(R.string.update_open_settings, (dialog, which) -> {
                        try {
                            Intent intent = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + requireContext().getPackageName()));
                            startActivity(intent);
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton(R.string.dialog_button_cancel, null)
                    .show();
            return;
        }
        try {
            Uri apkUri = FileProvider.getUriForFile(requireContext(),
                    requireContext().getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(requireContext(),
                    getString(R.string.update_install_failed, e.toString()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static int[] parseVersionParts(String version) {
        if (version == null) return new int[0];
        String[] parts = version.split("\\.");
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String digits = parts[i].replaceAll("[^0-9].*$", "");
            result[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits);
        }
        return result;
    }

    private void showInstallModsDialog(GameInstance gameInstance) {
        if (!gameInstance.isBuild42()) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.game_instance_install_mods)
                    .setMessage(R.string.mods_require_b42)
                    .setPositiveButton(R.string.dialog_button_ok, null)
                    .show();
            return;
        }
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * requireContext().getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);

        MaterialCheckBox zombieBuddyCb = new MaterialCheckBox(requireContext());
        zombieBuddyCb.setText(R.string.mod_zombiebuddy_title);
        zombieBuddyCb.setChecked(true);

        MaterialCheckBox betterFpsCb = new MaterialCheckBox(requireContext());
        betterFpsCb.setText(R.string.mod_betterfps_title);
        betterFpsCb.setChecked(true);

        MaterialCheckBox viewpointCb = new MaterialCheckBox(requireContext());
        viewpointCb.setText(R.string.mod_viewpoint_title);
        viewpointCb.setChecked(false);

        container.addView(zombieBuddyCb);
        container.addView(betterFpsCb);
        container.addView(viewpointCb);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.mods_dialog_title)
                .setView(container)
                .setCancelable(true)
                .setPositiveButton(R.string.dialog_button_confirm, (dialog, which) -> {
                    if (viewpointCb.isChecked()) {
                        Toast.makeText(requireContext(), R.string.mod_viewpoint_not_included, Toast.LENGTH_LONG).show();
                    }
                    int modsMask = 0;
                    if (zombieBuddyCb.isChecked()) modsMask |= ModPack.MOD_ZOMBIE_BUDDY;
                    if (betterFpsCb.isChecked()) modsMask |= ModPack.MOD_BETTER_FPS;
                    if (modsMask == 0) return;
                    Intent intent = new Intent(requireContext(), InstallerService.class);
                    intent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.INSTALL_MODS.ordinal());
                    intent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
                    intent.putExtra(InstallerService.EXTRA_MODS_MASK, modsMask);
                    requireContext().startForegroundService(intent);
                })
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .create()
                .show();
    }

    private void updateEmptyState() {
        if (binding == null) return;
        boolean empty = GameInstanceManager.requireSingleton().getInstances().isEmpty();
        binding.launcherEmptyStateLl.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    private void showLegalNoticeDialog() {
        AlertDialog legalNoticeDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.legal_notice_title)
                .setMessage(R.string.legal_notice_message)
                .setCancelable(false)
                .setPositiveButton(R.string.dialog_button_accept, (dialog, which) -> {
                    requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE)
                            .edit().putBoolean(C.shprefs.keys.IS_LEGAL_NOTICE_ACCEPTED, true).apply();
                    requireActivity().findViewById(android.R.id.content).setVisibility(View.VISIBLE);
                    updateDependencies();
                    requestNotificationPermission();
                })
                .create();
        legalNoticeDialog.show();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void showTaskProgressDialog(String title, String message, int progress, int progressMax) {
        if (title != null) {
            taskProgressDialogBinding.progressDialogTitleTv.setText(title);
            taskProgressDialogBinding.progressDialogTitleTv.setVisibility(View.VISIBLE);
        } else {
            taskProgressDialogBinding.progressDialogTitleTv.setVisibility(View.GONE);
        }

        if (message != null) {
            taskProgressDialogBinding.progressDialogMessageTv.setText(message);
            taskProgressDialogBinding.progressDialogMessageTv.setVisibility(View.VISIBLE);
        } else {
            taskProgressDialogBinding.progressDialogMessageTv.setVisibility(View.GONE);
        }

        taskProgressDialogBinding.progressDialogProgressLpi.setVisibility(View.VISIBLE);
        if (progress < 0)
            taskProgressDialogBinding.progressDialogProgressLpi.setIndeterminate(true);
        else {
            taskProgressDialogBinding.progressDialogProgressLpi.setIndeterminate(false);
            taskProgressDialogBinding.progressDialogProgressLpi.setMax(progressMax);
            taskProgressDialogBinding.progressDialogProgressLpi.setProgress(progress);
        }

        taskProgressDialogBinding.progressDialogOkMb.setVisibility(View.GONE);
        taskProgressDialogBinding.progressDialogCancelMb.setVisibility(View.VISIBLE);

        taskProgressDialog.show();
    }

    private void showTaskFinishedDialog(String title, String message) {
        if (title != null) {
            taskProgressDialogBinding.progressDialogTitleTv.setText(title);
            taskProgressDialogBinding.progressDialogTitleTv.setVisibility(View.VISIBLE);
        } else {
            taskProgressDialogBinding.progressDialogTitleTv.setVisibility(View.GONE);
        }

        if (message != null) {
            taskProgressDialogBinding.progressDialogMessageTv.setText(message);
            taskProgressDialogBinding.progressDialogMessageTv.setVisibility(View.VISIBLE);
        } else {
            taskProgressDialogBinding.progressDialogMessageTv.setVisibility(View.GONE);
        }

        taskProgressDialogBinding.progressDialogProgressLpi.setVisibility(View.GONE);

        taskProgressDialogBinding.progressDialogOkMb.setVisibility(View.VISIBLE);
        taskProgressDialogBinding.progressDialogCancelMb.setVisibility(View.GONE);

        taskProgressDialog.show();
    }

    private void updateDependencies() {
        boolean areDependenciesInstalled = requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE)
                .getBoolean(C.shprefs.keys.ARE_DEPENDENCIES_INSTALLED, false);
        // Existing installs from before the JRE 21/25 bundles existed have
        // the flag set but are missing the versioned JREs: re-run the
        // (hash-based, selective) installer task to fill the gap.
        boolean jre25Installed = new File(AppStorage.requireSingleton().getHomePath()
                + "/" + C.deps.JRE_25 + "/lib/server/libjvm.so").exists();
        if (!areDependenciesInstalled || !jre25Installed) {
            Intent installerIntent = new Intent(requireContext(), InstallerService.class);
            installerIntent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.INSTALL_DEPENDENCIES.ordinal());
            requireContext().startForegroundService(installerIntent);
        }
    }

    private void bindInstallerService() {
        Intent intent = new Intent(requireContext(), InstallerService.class);
        requireContext().bindService(intent, this.installerServiceConnection, 0);
    }

    private void unbindInstallerService() {
        if (this.isInstallerServiceBound) {
            requireContext().unbindService(this.installerServiceConnection);
            isInstallerServiceBound = false;
            installerService = null;
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        if (adapter != null) {
            adapter.notifyDataSetChanged();
            updateEmptyState();
        }
        checkForUpdates();
        bindInstallerService();

        IntentFilter filter = new IntentFilter();
        filter.addAction(InstallerService.ACTION_STARTED);
        LocalBroadcastManager.getInstance(requireContext()).registerReceiver(taskProgressReceiver, filter);
    }

    @Override
    public void onPause() {
        super.onPause();

        unbindInstallerService();

        LocalBroadcastManager.getInstance(requireContext()).unregisterReceiver(taskProgressReceiver);
    }
}
