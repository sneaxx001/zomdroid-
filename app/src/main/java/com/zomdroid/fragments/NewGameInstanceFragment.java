package com.zomdroid.fragments;

import static android.content.Context.MODE_PRIVATE;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.view.MenuHost;
import androidx.core.view.MenuProvider;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.navigation.Navigation;

import com.zomdroid.C;
import com.zomdroid.InstallerService;
import com.zomdroid.R;
import com.zomdroid.databinding.FragmentNewGameInstanceBinding;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.InstallationPreset;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.game.PresetManager;
import com.zomdroid.gog.GogInstallerExtractor;
import com.zomdroid.gog.PrefixedZip;
import com.zomdroid.mods.ModPack;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public class NewGameInstanceFragment extends Fragment {
    private FragmentNewGameInstanceBinding binding;
    private Uri gameFilesZipUri = null;
    private String selectedFileName = null;
    private String archiveKind = GogInstallerExtractor.KIND_GAME_ZIP;
    private InstallationPreset detectedPreset = null;
    private boolean detectionDone = true;
    private int detectionRequestId = 0;

    // Opens the system picker in Download with all file types so GOG's bare
    // .sh installers, ZIPs and ZIP-of-installers bundles can all be selected.
    private final ActivityResultLauncher<String[]> actionOpenDocumentLauncher =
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
                if (uri == null) return;
                selectGameFile(uri);
            });

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentNewGameInstanceBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        MenuHost menuHost = requireActivity();
        menuHost.addMenuProvider(new MenuProvider() {
            @Override
            public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                menuInflater.inflate(R.menu.menu_new_game_instance, menu);
            }

            @Override
            public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                if (menuItem.getItemId() == R.id.action_install) {
                    return tryInstall();
                }
                return false;
            }
        }, getViewLifecycleOwner(), Lifecycle.State.RESUMED);

        binding.newGameInstanceInstallMb.setOnClickListener(v -> tryInstall());

        binding.newGameInstanceSourceRg.setOnCheckedChangeListener((group, checkedId) -> {
            boolean fromUrl = checkedId == R.id.new_game_instance_source_url_rb;
            binding.newGameInstanceUrlContainerLl.setVisibility(fromUrl ? View.VISIBLE : View.GONE);
            binding.newGameInstanceFileContainerLl.setVisibility(fromUrl ? View.GONE : View.VISIBLE);
        });

        SharedPreferences prefs = requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE);
        String lastUrl = prefs.getString(C.shprefs.keys.LAST_GAME_DOWNLOAD_URL, null);
        if (lastUrl != null && !lastUrl.isEmpty()) {
            binding.newGameInstanceUrlEt.setText(lastUrl);
        }

        binding.newGameInstanceNameEt.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                v.clearFocus();
            }
            return false;
        });

        binding.newGameInstanceUrlEt.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                v.clearFocus();
            }
            return false;
        });

        binding.newGameInstanceNameEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!GameInstance.isValidName(s.toString())) {
                    binding.newGameInstanceNameEt.setError(getString(R.string.game_instance_name_invalid));
                } else if (!GameInstance.isUniqueName(s.toString())) {
                    binding.newGameInstanceNameEt.setError(getString(R.string.game_instance_name_already_exists));
                } else {
                    binding.newGameInstanceNameEt.setError(null);
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        binding.newGameInstancePresetS.setAdapter(new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, PresetManager.getPresets()));
        binding.newGameInstancePresetS.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View selectedView, int position, long id) {
                InstallationPreset preset = (InstallationPreset) parent.getItemAtPosition(position);
                updateModsSectionForPreset(preset);
                if (preset != null && preset.name.startsWith("Build 42")) {
                    // Build 42.12+ is the correct default for modern/GOG Build 42
                    // packages until detection says otherwise.
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        binding.newGameInstanceFilesHelpIb.setOnClickListener(v -> {
            Navigation.findNavController(v).navigate(R.id.guide_fragment);
        });

        binding.newGameInstanceFilesBrowseIb.setOnClickListener(v -> {
            actionOpenDocumentLauncher.launch(new String[]{"*/*"});
        });
    }

    private void selectGameFile(Uri uri) {
        gameFilesZipUri = uri;
        selectedFileName = extractFileName(uri);
        detectedPreset = null;
        archiveKind = GogInstallerExtractor.KIND_GAME_ZIP;
        detectionDone = false;
        int requestId = ++detectionRequestId;
        binding.newGameInstanceFilesPathEt.setText(selectedFileName != null
                ? selectedFileName : uri.getLastPathSegment());
        detectAndApply(uri, selectedFileName, requestId, false);
    }

    // Reads only the archive's central directory (or the shell header for a GOG
    // installer) in the background. Never scan a multi-gigabyte archive on the
    // UI thread.
    private void detectAndApply(Uri uri, String fileName, int requestId, boolean continueInstall) {
        Context appCtx = requireContext().getApplicationContext();
        new Thread(() -> {
            Detection detection = detect(appCtx, uri, fileName);
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded() || binding == null || requestId != detectionRequestId) return;
                if (detection == null) {
                    detectionDone = true;
                    gameFilesZipUri = null;
                    detectedPreset = null;
                    archiveKind = GogInstallerExtractor.KIND_GAME_ZIP;
                    binding.newGameInstanceInstallMb.setEnabled(true);
                    Toast.makeText(requireContext(), R.string.game_instance_unsupported_extension,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                applyDetection(detection);
                detectionDone = true;
                if (continueInstall) {
                    binding.newGameInstanceInstallMb.setEnabled(true);
                    tryInstall();
                }
            });
        }, "game-file-detect").start();
    }

    private void applyDetection(Detection detection) {
        detectedPreset = detection.preset;
        archiveKind = detection.archiveKind;
        if (detectedPreset != null) {
            int idx = PresetManager.getPresets().indexOf(detectedPreset);
            if (idx >= 0) binding.newGameInstancePresetS.setSelection(idx);
        } else if (GogInstallerExtractor.KIND_INSTALLER.equals(archiveKind)
                || GogInstallerExtractor.KIND_BUNDLE.equals(archiveKind)) {
            binding.newGameInstancePresetS.setSelection(PresetManager.PRESET_BUILD_42_12);
        }
    }

    private boolean tryInstall() {
        String name = binding.newGameInstanceNameEt.getText().toString();
        if (!GameInstance.isValidName(name)) {
            Toast.makeText(requireContext(), R.string.game_instance_name_invalid, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!GameInstance.isUniqueName(name)) {
            Toast.makeText(requireContext(), R.string.game_instance_name_already_exists, Toast.LENGTH_SHORT).show();
            return false;
        }

        boolean fromUrl = binding.newGameInstanceSourceUrlRb.isChecked();
        String downloadUrl = null;
        if (fromUrl) {
            downloadUrl = Objects.toString(binding.newGameInstanceUrlEt.getText(), "").trim();
            if (downloadUrl.isEmpty()) {
                binding.newGameInstanceUrlEt.setError(getString(R.string.download_url_required));
                binding.newGameInstanceUrlEt.requestFocus();
                return false;
            }
            if (!isHttpUrl(downloadUrl)) {
                binding.newGameInstanceUrlEt.setError(getString(R.string.download_url_invalid));
                binding.newGameInstanceUrlEt.requestFocus();
                return false;
            }
        } else if (gameFilesZipUri == null) {
            Toast.makeText(requireContext(), R.string.game_instance_no_file_selected, Toast.LENGTH_SHORT).show();
            return false;
        } else if (!detectionDone) {
            binding.newGameInstanceInstallMb.setEnabled(false);
            Toast.makeText(requireContext(), R.string.new_game_instance_analyzing, Toast.LENGTH_SHORT).show();
            detectAndApply(gameFilesZipUri, selectedFileName, detectionRequestId, true);
            return false;
        }

        InstallationPreset preset = (InstallationPreset) binding.newGameInstancePresetS.getSelectedItem();
        boolean isBuild41 = preset != null
                && ("41".equals(preset.buildVersion) || (preset.buildVersion == null && preset.name.contains("41")));
        int modsMask = 0;
        if (!isBuild41) {
            if (binding.newGameInstanceModZbCb.isChecked()) modsMask |= ModPack.MOD_ZOMBIE_BUDDY;
            if (binding.newGameInstanceModFpsCb.isChecked()) modsMask |= ModPack.MOD_BETTER_FPS;
            if (binding.newGameInstanceModViewpointCb.isChecked()) {
                Toast.makeText(requireContext(), R.string.mod_viewpoint_not_included, Toast.LENGTH_LONG).show();
            }
        }

        GameInstance gameInstance;
        try {
            gameInstance = new GameInstance(name, preset);
        } catch (FileSystemException e) {
            throw new RuntimeException(e);
        }

        GameInstanceManager.requireSingleton().registerInstance(gameInstance);

        Intent installerIntent = new Intent(requireContext(), InstallerService.class);
        if (fromUrl) {
            installerIntent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.DOWNLOAD_GAME_INSTANCE.ordinal());
            installerIntent.putExtra(InstallerService.EXTRA_DOWNLOAD_URL, downloadUrl);
            requireContext().getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE)
                    .edit().putString(C.shprefs.keys.LAST_GAME_DOWNLOAD_URL, downloadUrl).apply();
        } else {
            installerIntent.putExtra(InstallerService.EXTRA_COMMAND, InstallerService.Task.CREATE_GAME_INSTANCE.ordinal());
            installerIntent.putExtra(InstallerService.EXTRA_ARCHIVE_URI, gameFilesZipUri);
            installerIntent.putExtra(InstallerService.EXTRA_ARCHIVE_KIND, archiveKind);
        }
        installerIntent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
        installerIntent.putExtra(InstallerService.EXTRA_MODS_MASK, modsMask);
        Navigation.findNavController(binding.getRoot()).navigateUp();
        requireContext().startForegroundService(installerIntent);

        return true;
    }

    private void updateModsSectionForPreset(InstallationPreset preset) {
        boolean isBuild41 = preset != null
                && ("41".equals(preset.buildVersion) || (preset.buildVersion == null && preset.name.contains("41")));
        if (isBuild41) {
            binding.newGameInstanceModZbCb.setChecked(false);
            binding.newGameInstanceModFpsCb.setChecked(false);
            binding.newGameInstanceModViewpointCb.setChecked(false);
            binding.newGameInstanceModsHintTv.setText(R.string.mods_require_b42);
        } else {
            binding.newGameInstanceModZbCb.setChecked(true);
            binding.newGameInstanceModFpsCb.setChecked(true);
            binding.newGameInstanceModViewpointCb.setChecked(false);
            binding.newGameInstanceModsHintTv.setText(R.string.mods_section_hint);
        }
        binding.newGameInstanceModZbCb.setEnabled(!isBuild41);
        binding.newGameInstanceModFpsCb.setEnabled(!isBuild41);
        binding.newGameInstanceModViewpointCb.setEnabled(!isBuild41);
    }

    private static boolean isHttpUrl(String value) {
        try {
            URL url = new URL(value);
            return ("http".equals(url.getProtocol()) || "https".equals(url.getProtocol()))
                    && url.getHost() != null && !url.getHost().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private String extractFileName(Uri uri) {
        if (isFileUri(uri)) return new File(uri.getPath()).getName();
        String fileName = null;
        ContentResolver contentResolver = requireContext().getContentResolver();
        Cursor cursor = contentResolver.query(
                uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                null,
                null,
                null
        );
        if (cursor != null && cursor.moveToFirst()) {
            int nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            if (nameIndex != -1) {
                fileName = cursor.getString(nameIndex);
            }
            cursor.close();
        }
        return fileName;
    }

    private static final class Detection {
        final InstallationPreset preset;
        final String archiveKind;

        Detection(InstallationPreset preset, String archiveKind) {
            this.preset = preset;
            this.archiveKind = archiveKind;
        }
    }

    private Detection detect(Context ctx, Uri uri, String fileName) {
        if (isFileUri(uri) && new File(uri.getPath()).isDirectory()) {
            InstallationPreset preset = PresetManager.detectFromGameDir(new File(uri.getPath()));
            return preset == null ? null : new Detection(preset, GogInstallerExtractor.KIND_FOLDER);
        }

        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        boolean nameSh = lowerName.endsWith(".sh");

        // Sniff the head through a normal stream: this works for content URIs
        // whose provider does not offer a seekable descriptor.
        boolean makeself = false;
        boolean zipHead = false;
        try {
            if (isFileUri(uri)) {
                makeself = GogInstallerExtractor.isMakeselfInstaller(new File(uri.getPath()));
            } else {
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in == null) return null;
                    byte[] head = GogInstallerExtractor.readHead(in);
                    makeself = GogInstallerExtractor.isMakeselfInstaller(head);
                    zipHead = head.length >= 4
                            && head[0] == 'P' && head[1] == 'K'
                            && (head[2] == 3 || head[2] == 5 || head[2] == 7);
                }
            }
        } catch (IOException | SecurityException e) {
            return null;
        }

        List<String> names = entryNames(ctx, uri);
        List<InstallationPreset> presets = PresetManager.getPresets();

        if (makeself || nameSh) {
            // A bare GOG Linux installer: shell script with a ZIP appended.
            // If the provider cannot expose it as a seekable channel we can
            // still install it (InstallerService spools it); the preset is
            // reconciled from the extracted files afterwards.
            if (!makeself && names == null) return null;
            if (names != null) {
                int idx = PresetManager.detectPresetIndex(names);
                return new Detection(presets.get(idx), GogInstallerExtractor.KIND_INSTALLER);
            }
            return new Detection(presets.get(PresetManager.PRESET_BUILD_42_12),
                    GogInstallerExtractor.KIND_INSTALLER);
        }

        if (names == null) {
            // Some content providers are not seekable; a ZIP header is enough
            // to let the streaming extractor try, keeping the user's preset.
            if (zipHead) return new Detection(null, GogInstallerExtractor.KIND_GAME_ZIP);
            return null;
        }

        if (GogInstallerExtractor.isInstallerBundle(names)) {
            int idx = PresetManager.PRESET_BUILD_42_12;
            for (String n : names) {
                if (n.toLowerCase(Locale.ROOT).endsWith(".sh")) {
                    // GOG installer bundle: actual build is reconciled once
                    // the installer inside has been unpacked.
                    break;
                }
            }
            return new Detection(presets.get(idx), GogInstallerExtractor.KIND_BUNDLE);
        }

        int idx = PresetManager.detectPresetIndex(names);
        return new Detection(presets.get(idx), GogInstallerExtractor.KIND_GAME_ZIP);
    }

    private List<String> entryNames(Context ctx, Uri uri) {
        ParcelFileDescriptor pfd;
        try {
            pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
        } catch (Exception e) {
            return null;
        }
        if (pfd == null) return null;
        try (ParcelFileDescriptor.AutoCloseInputStream in =
                     new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            FileChannel ch = in.getChannel();
            try (ZipFile archive = PrefixedZip.open(ch)) {
                List<String> names = new ArrayList<>();
                for (Enumeration<ZipArchiveEntry> en = archive.getEntries(); en.hasMoreElements(); ) {
                    names.add(en.nextElement().getName());
                }
                return names;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isFileUri(Uri uri) {
        return "file".equals(uri.getScheme());
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
