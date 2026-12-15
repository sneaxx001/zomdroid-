package com.zomdroid.fragments;

import static android.content.Context.MODE_PRIVATE;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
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
import com.zomdroid.mods.ModPack;

import java.net.URL;
import java.nio.file.FileSystemException;
import java.util.Objects;

public class NewGameInstanceFragment extends Fragment {
    private FragmentNewGameInstanceBinding binding;
    private final String ZIP_MIME = "application/zip";
    private Uri gameFilesZipUri = null;
    private final ActivityResultLauncher<String> actionOpenDocumentLauncher = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri == null) return;
                ContentResolver contentResolver = requireContext().getContentResolver();
                if (Objects.equals(contentResolver.getType(uri), ZIP_MIME)) {
                    gameFilesZipUri = uri;
                    String fileName = null;
                    Cursor cursor = requireContext().getContentResolver().query(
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
                    binding.newGameInstanceFilesPathEt.setText(fileName);
                } else {
                    Toast.makeText(requireContext(), getString(R.string.game_instance_unsupported_extension), Toast.LENGTH_SHORT).show();
                }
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
                updateModsSectionForPreset((InstallationPreset) parent.getItemAtPosition(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        binding.newGameInstanceFilesHelpIb.setOnClickListener(v -> {
            Navigation.findNavController(v).navigate(R.id.guide_fragment);
        });

        binding.newGameInstanceFilesBrowseIb.setOnClickListener(v -> {
            actionOpenDocumentLauncher.launch(ZIP_MIME);
        });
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
        }

        InstallationPreset preset = (InstallationPreset) binding.newGameInstancePresetS.getSelectedItem();
        boolean isBuild41 = preset != null && preset.name.contains("41");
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
        }
        installerIntent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
        installerIntent.putExtra(InstallerService.EXTRA_MODS_MASK, modsMask);
        Navigation.findNavController(binding.getRoot()).navigateUp();
        requireContext().startForegroundService(installerIntent);

        return true;
    }

    private void updateModsSectionForPreset(InstallationPreset preset) {
        boolean isBuild41 = preset != null && preset.name.contains("41");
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

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }


}
