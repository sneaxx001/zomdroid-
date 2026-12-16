package com.zomdroid.fragments;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.zomdroid.AppStorage;
import com.zomdroid.C;
import com.zomdroid.FileUtils;
import com.zomdroid.InstallerService;
import com.zomdroid.LauncherPreferences;
import com.zomdroid.R;
import com.zomdroid.TaskProgressListener;
import com.zomdroid.databinding.FragmentInstanceSettingsBinding;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.perf.InstanceDefaults;
import com.zomdroid.tools.InstanceBackup;
import com.zomdroid.tools.InstanceTools;
import com.zomdroid.tools.ModsDialog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Per-instance settings (renderer, driver, heap, scale, audio, FPS overlay, auto backup)
 * plus the instance toolbox: backup/restore saves, full export/import, mod manager,
 * storage, repair and diagnostics.
 */
public class InstanceSettingsFragment extends Fragment {
    private static final String LOG_TAG = InstanceSettingsFragment.class.getName();
    private static final String ARG_INSTANCE_NAME = "instanceName";

    private FragmentInstanceSettingsBinding binding;
    private GameInstance instance;
    private boolean pendingFullImport;
    private AlertDialog workDialog;
    private TextView workMessageTv;
    private ProgressBar workProgressBar;

    private final ActivityResultLauncher<String> createSavesBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                if (uri != null && instance != null) startExport(uri, false);
            });

    private final ActivityResultLauncher<String> createFullExportLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                if (uri != null && instance != null) startExport(uri, true);
            });

    private final ActivityResultLauncher<String[]> openBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null || instance == null) return;
                if (pendingFullImport) {
                    confirmImport(uri);
                } else {
                    confirmRestore(uri);
                }
            });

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
                if (uri == null || instance == null) return;
                Intent intent = new Intent(requireContext(), InstallerService.class);
                intent.putExtra(InstallerService.EXTRA_COMMAND,
                        InstallerService.Task.IMPORT_MOD_ZIP.ordinal());
                intent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, instance.getName());
                intent.putExtra(InstallerService.EXTRA_MOD_ZIP_URI, uri);
                requireContext().startForegroundService(intent);
            });

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentInstanceSettingsBinding.inflate(inflater, container, false);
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

        bindValues();

        binding.instanceSettingsSaveMb.setOnClickListener(v -> saveSettings());
        binding.instanceSettingsMarketplaceMb.setOnClickListener(v -> {
            Bundle args = new Bundle();
            args.putString("instanceName", instance.getName());
            Navigation.findNavController(v).navigate(
                    R.id.action_instance_settings_to_marketplace, args);
        });
        binding.instanceSettingsModsMb.setOnClickListener(v ->
                ModsDialog.show(this, instance, null));
        binding.instanceSettingsAddModMb.setOnClickListener(v -> modZipLauncher.launch(new String[]{
                "application/zip", "application/x-zip-compressed", "application/octet-stream"}));
        binding.instanceSettingsAddModLinkMb.setOnClickListener(v ->
                ModsDialog.showAddFromLink(this, instance));
        binding.instanceSettingsStorageMb.setOnClickListener(v -> showStorageDialog());
        binding.instanceSettingsBackupSavesMb.setOnClickListener(v ->
                createSavesBackupLauncher.launch("zomdroid-saves-" + instance.getName()
                        + "-" + timestamp() + ".zip"));
        binding.instanceSettingsRestoreSavesMb.setOnClickListener(v -> {
            pendingFullImport = false;
            openBackupLauncher.launch(new String[]{"application/zip", "application/x-zip-compressed",
                    "application/octet-stream", "*/*"});
        });
        binding.instanceSettingsExportMb.setOnClickListener(v ->
                createFullExportLauncher.launch("zomdroid-instance-" + instance.getName()
                        + "-" + timestamp() + ".zip"));
        binding.instanceSettingsImportMb.setOnClickListener(v -> {
            pendingFullImport = true;
            openBackupLauncher.launch(new String[]{"application/zip", "application/x-zip-compressed",
                    "application/octet-stream", "*/*"});
        });
        binding.instanceSettingsRepairMb.setOnClickListener(v -> runRepair());
        binding.instanceSettingsDiagnosticsMb.setOnClickListener(v -> runDiagnostics());
    }

    private String timestamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
    }

    private void bindValues() {
        if (binding == null || instance == null) return;
        LauncherPreferences prefs = LauncherPreferences.requireSingleton();
        binding.instanceSettingsNameTv.setText(instance.getName() + " • "
                + (instance.getPresetName() != null ? instance.getPresetName()
                : instance.getBuildVersion()));

        String[] rendererValues = {"", "GL4ES", "ZINK_ZFA", "ZINK_OSMESA"};
        String[] rendererLabels = {getString(R.string.renderer_auto), "GL4ES", "ZINK_ZFA", "ZINK_OSMESA"};
        ArrayAdapter<String> rendererAdapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, rendererLabels);
        binding.instanceSettingsRendererS.setAdapter(rendererAdapter);
        String currentRenderer = instance.getRendererOverride() == null ? "" : instance.getRendererOverride();
        int rendererIndex = 0;
        for (int i = 0; i < rendererValues.length; i++) {
            if (rendererValues[i].equals(currentRenderer)) rendererIndex = i;
        }
        binding.instanceSettingsRendererS.setSelection(rendererIndex);

        ArrayAdapter<LauncherPreferences.VulkanDriver> driverAdapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, LauncherPreferences.VulkanDriver.values());
        binding.instanceSettingsDriverS.setAdapter(driverAdapter);
        LauncherPreferences.VulkanDriver driver = InstanceDefaults.effectiveVulkanDriver(instance, prefs);
        binding.instanceSettingsDriverS.setSelection(driverAdapter.getPosition(driver));

        String heap = instance.getHeapOverride();
        binding.instanceSettingsHeapEt.setText(heap == null ? "" : heap);

        int scalePercent = (int) Math.round(InstanceDefaults.effectiveRenderScale(instance, prefs) * 100);
        binding.instanceSettingsScaleSb.setProgress(scalePercent);
        binding.instanceSettingsScalePercentTv.setText(
                getResources().getString(R.string.percentage_format, scalePercent));
        binding.instanceSettingsScaleSb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                binding.instanceSettingsScalePercentTv.setText(
                        getResources().getString(R.string.percentage_format, progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        String[] audioValues = {"", "AAUDIO", "OPENSL"};
        String[] audioLabels = {getString(R.string.renderer_auto), "AAUDIO", "OPENSL"};
        ArrayAdapter<String> audioAdapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, audioLabels);
        binding.instanceSettingsAudioS.setAdapter(audioAdapter);
        String currentAudio = instance.getAudioApiOverride() == null ? "" : instance.getAudioApiOverride();
        int audioIndex = 0;
        for (int i = 0; i < audioValues.length; i++) {
            if (audioValues[i].equals(currentAudio)) audioIndex = i;
        }
        binding.instanceSettingsAudioS.setSelection(audioIndex);

        binding.instanceSettingsOverlaySwitch.setChecked(
                InstanceDefaults.effectiveShowPerfOverlay(instance, prefs));
        binding.instanceSettingsAutoBackupSwitch.setChecked(instance.isAutoBackupEnabled());
    }

    private void saveSettings() {
        if (binding == null || instance == null) return;
        String[] rendererValues = {"", "GL4ES", "ZINK_ZFA", "ZINK_OSMESA"};
        int rendererPos = binding.instanceSettingsRendererS.getSelectedItemPosition();
        String renderer = rendererPos >= 0 && rendererPos < rendererValues.length
                ? rendererValues[rendererPos] : "";
        instance.setRendererOverride(renderer.isEmpty() ? null : renderer);
        if (!renderer.isEmpty() && renderer.startsWith("ZINK")) {
            Object selectedDriver = binding.instanceSettingsDriverS.getSelectedItem();
            if (selectedDriver instanceof LauncherPreferences.VulkanDriver) {
                instance.setVulkanDriverOverride(((LauncherPreferences.VulkanDriver) selectedDriver).name());
            }
        } else {
            instance.setVulkanDriverOverride(null);
        }

        String heap = binding.instanceSettingsHeapEt.getText().toString().trim();
        instance.setHeapOverride(heap.isEmpty() ? null : heap);

        instance.setRenderScaleOverride(binding.instanceSettingsScaleSb.getProgress() / 100f);

        String[] audioValues = {"", "AAUDIO", "OPENSL"};
        int audioPos = binding.instanceSettingsAudioS.getSelectedItemPosition();
        String audio = audioPos >= 0 && audioPos < audioValues.length ? audioValues[audioPos] : "";
        instance.setAudioApiOverride(audio.isEmpty() ? null : audio);

        instance.setPerfOverlayOverride(binding.instanceSettingsOverlaySwitch.isChecked());
        instance.setAutoBackupEnabled(binding.instanceSettingsAutoBackupSwitch.isChecked());

        GameInstanceManager.requireSingleton().saveInstances();
        Toast.makeText(requireContext(), R.string.instance_settings_saved, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- export

    private void startExport(Uri uri, boolean full) {
        if (!isAdded() || instance == null) return;
        final Context app = requireContext().getApplicationContext();
        final GameInstance inst = instance;
        showWorkDialog(getString(R.string.backup_progress_title), getString(R.string.backup_exporting));
        new Thread(() -> {
            File tmp = new File(app.getCacheDir(), "zomdroid-export-" + System.nanoTime() + ".zip");
            try {
                TaskProgressListener listener = (message, progress, progressMax) -> {
                    if (progress >= 0) updateWorkProgress(progress, null);
                };
                if (full) {
                    InstanceBackup.exportInstance(inst, tmp, listener);
                } else {
                    InstanceBackup.backupSaves(inst, tmp, listener);
                }
                try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IOException("Cannot open " + uri);
                    try (InputStream in = new FileInputStream(tmp)) {
                        byte[] buffer = new byte[256 * 1024];
                        int read;
                        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    }
                }
                final String label = displayName(app, uri);
                postUi(() -> {
                    dismissWorkDialog();
                    if (isAdded()) showMessage(getString(R.string.backup_done_title),
                            getString(R.string.backup_exported, label));
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "Backup export failed", e);
                final String error = friendlyError(app, e);
                postUi(() -> {
                    dismissWorkDialog();
                    if (isAdded()) showMessage(getString(R.string.backup_progress_title),
                            getString(R.string.backup_export_failed, error));
                });
            } finally {
                FileUtils.deleteDirectory(tmp);
            }
        }, "instance-export").start();
    }

    private void confirmRestore(Uri uri) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.backup_confirm_restore_title)
                .setMessage(R.string.backup_confirm_restore_message)
                .setPositiveButton(R.string.dialog_button_confirm, (d, w) -> runRestore(uri, false))
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show();
    }

    private void confirmImport(Uri uri) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.backup_confirm_import_title)
                .setMessage(R.string.backup_confirm_import_message)
                .setPositiveButton(R.string.dialog_button_confirm, (d, w) -> runRestore(uri, true))
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show();
    }

    private void runRestore(Uri uri, boolean full) {
        if (!isAdded() || instance == null) return;
        final Context app = requireContext().getApplicationContext();
        final GameInstance inst = instance;
        showWorkDialog(getString(R.string.restore_progress_title), getString(R.string.restore_progress_title));
        new Thread(() -> {
            try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("Cannot open " + uri);
                if (full) {
                    InstanceBackup.importInstance(inst, in, null);
                } else {
                    InstanceBackup.restoreSaves(inst, in, null);
                }
                GameInstanceManager.requireSingleton().saveInstances();
                postUi(() -> {
                    dismissWorkDialog();
                    if (isAdded()) {
                        bindValues();
                        showMessage(getString(R.string.instance_tools_backup_title),
                                getString(R.string.restore_done));
                    }
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "Restore failed", e);
                final String error = friendlyError(app, e);
                postUi(() -> {
                    dismissWorkDialog();
                    if (isAdded()) showMessage(getString(R.string.restore_progress_title),
                            getString(R.string.restore_failed, error));
                });
            }
        }, "instance-restore").start();
    }

    // ---------------------------------------------------------------- repair & diagnostics

    private void runRepair() {
        if (!isAdded() || instance == null) return;
        final Context app = requireContext().getApplicationContext();
        final GameInstance inst = instance;
        showWorkDialog(getString(R.string.repair_progress_title), getString(R.string.repair_progress_title));
        new Thread(() -> {
            try {
                final String report = InstanceTools.repair(app, inst);
                postUi(() -> {
                    dismissWorkDialog();
                    if (!isAdded()) return;
                    bindValues();
                    showMessage(getString(R.string.repair_done_title), report);
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "Repair failed", e);
                postUi(() -> {
                    dismissWorkDialog();
                    if (isAdded()) showMessage(getString(R.string.repair_failed_title), e.toString());
                });
            }
        }, "instance-repair").start();
    }

    private void runDiagnostics() {
        if (!isAdded() || instance == null) return;
        final Context app = requireContext().getApplicationContext();
        final GameInstance inst = instance;
        new Thread(() -> {
            try {
                final String report = InstanceTools.buildReport(app, inst);
                postUi(() -> {
                    if (isAdded()) showDiagnosticsDialog(report);
                });
            } catch (Exception e) {
                Log.e(LOG_TAG, "Diagnostics failed", e);
                postUi(() -> {
                    if (isAdded()) showMessage(getString(R.string.diagnostics_title),
                            getString(R.string.diagnostics_failed, e.toString()));
                });
            }
        }, "instance-diagnostics").start();
    }

    private void showDiagnosticsDialog(String report) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.diagnostics_title)
                .setMessage(report)
                .setPositiveButton(R.string.diagnostics_share, (d, w) -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_TEXT, report);
                    startActivity(Intent.createChooser(send, null));
                })
                .setNeutralButton(R.string.diagnostics_log_share, (d, w) -> shareLastLog())
                .setNegativeButton(R.string.dialog_button_close, null)
                .show();
    }

    private void shareLastLog() {
        String home = AppStorage.requireSingleton().getHomePath();
        File logFile = new File(home, "log.txt");
        if (!logFile.isFile()) logFile = new File(home, "lastlog.txt");
        if (!logFile.isFile()) {
            Toast.makeText(requireContext(), R.string.diagnostics_no_log, Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = DocumentsContract.buildDocumentUri(C.STORAGE_PROVIDER_AUTHORITY,
                logFile.getAbsolutePath());
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, null));
    }

    // ---------------------------------------------------------------- storage

    private void showStorageDialog() {
        if (instance == null) return;
        final Context app = requireContext().getApplicationContext();
        final GameInstance inst = instance;
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        container.setPadding(padding, padding / 2, padding, 0);

        TextView sizesTv = new TextView(requireContext());
        sizesTv.setText(R.string.storage_calculating);
        container.addView(sizesTv);

        MaterialButton clearCacheMb = new MaterialButton(requireContext());
        clearCacheMb.setText(R.string.storage_clear_cache);
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearParams.topMargin = padding / 2;
        container.addView(clearCacheMb, clearParams);
        clearCacheMb.setOnClickListener(v -> {
            File cacheDir = new File(AppStorage.requireSingleton().getCachePath());
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File file : files) FileUtils.deleteDirectory(file);
            }
            Toast.makeText(requireContext(), R.string.storage_cache_cleared, Toast.LENGTH_SHORT).show();
        });

        MaterialButton deleteDownloadsMb = new MaterialButton(requireContext());
        deleteDownloadsMb.setText(R.string.storage_delete_downloads);
        LinearLayout.LayoutParams downloadsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        downloadsParams.topMargin = padding / 4;
        container.addView(deleteDownloadsMb, downloadsParams);
        deleteDownloadsMb.setOnClickListener(v -> {
            FileUtils.deleteDirectory(new File(inst.getHomePath() + "/downloads"));
            Toast.makeText(requireContext(), R.string.storage_downloads_deleted, Toast.LENGTH_SHORT).show();
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.storage_title)
                .setView(container)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .create();
        dialog.show();

        new Thread(() -> {
            long total = InstanceTools.dirSize(new File(inst.getHomePath()));
            long game = InstanceTools.dirSize(new File(inst.getGamePath()));
            long mods = InstanceTools.dirSize(new File(inst.getModsPath()));
            String text = app.getString(R.string.storage_total, formatSize(total)) + "\n"
                    + app.getString(R.string.storage_game, formatSize(game)) + "\n"
                    + app.getString(R.string.storage_mods, formatSize(mods));
            postUi(() -> {
                if (dialog.isShowing()) sizesTv.setText(text);
            });
        }, "instance-storage").start();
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

    private int dp(int value) {
        return (int) (value * requireContext().getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- helpers

    private void showWorkDialog(String title, String message) {
        if (!isAdded()) return;
        dismissWorkDialog();
        LinearLayout container = new LinearLayout(requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        container.setPadding(padding, padding / 2, padding, 0);
        workMessageTv = new TextView(requireContext());
        workMessageTv.setText(message);
        workProgressBar = new ProgressBar(requireContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        workProgressBar.setMax(100);
        workProgressBar.setIndeterminate(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = padding / 2;
        container.addView(workMessageTv);
        container.addView(workProgressBar, params);
        workDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setView(container)
                .setCancelable(false)
                .create();
        workDialog.show();
    }

    private void updateWorkProgress(int progress, String message) {
        postUi(() -> {
            if (workDialog == null || !workDialog.isShowing()) return;
            workProgressBar.setIndeterminate(false);
            workProgressBar.setProgress(progress);
            if (message != null && workMessageTv != null) workMessageTv.setText(message);
        });
    }

    private void dismissWorkDialog() {
        if (workDialog != null) {
            if (workDialog.isShowing()) workDialog.dismiss();
            workDialog = null;
        }
        workMessageTv = null;
        workProgressBar = null;
    }

    private void postUi(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }

    private void showMessage(String title, String message) {
        if (!isAdded()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .show();
    }

    private static String friendlyError(Context app, Exception e) {
        String message = e.getMessage();
        if (InstanceBackup.NO_SAVES_MARKER.equals(message)) {
            return app.getString(R.string.backup_no_saves);
        }
        if (InstanceBackup.NOT_A_BACKUP_MARKER.equals(message)) {
            return app.getString(R.string.backup_not_valid);
        }
        return message == null || message.isEmpty() ? e.toString() : message;
    }

    private static String displayName(Context context, Uri uri) {
        try (android.database.Cursor cursor = context.getContentResolver()
                .query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        if (last == null) return uri.toString();
        int slash = last.lastIndexOf('/');
        return slash >= 0 ? last.substring(slash + 1) : last;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        dismissWorkDialog();
        binding = null;
    }
}
