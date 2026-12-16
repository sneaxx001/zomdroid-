package com.zomdroid.fragments;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;

import com.zomdroid.AppStorage;
import com.zomdroid.C;
import com.zomdroid.LauncherPreferences;
import com.zomdroid.R;
import com.zomdroid.databinding.FragmentSettingsBinding;
import com.zomdroid.perf.PerformanceProfile;

import java.io.File;

public class SettingsFragment extends Fragment {
    private FragmentSettingsBinding binding;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentSettingsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // Renderer spinner
        ArrayAdapter<LauncherPreferences.Renderer> rendererArrayAdapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, LauncherPreferences.Renderer.values());
        binding.settingsRendererS.setAdapter(rendererArrayAdapter);
        binding.settingsRendererS.setSelection(
                rendererArrayAdapter.getPosition(LauncherPreferences.requireSingleton().getRenderer()));
        binding.settingsRendererS.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                LauncherPreferences.Renderer renderer = (LauncherPreferences.Renderer) parent.getSelectedItem();
                LauncherPreferences.requireSingleton().setRenderer(renderer);
                switch (renderer) {
                    case ZINK_ZFA:
                    case ZINK_OSMESA:
                        binding.settingsVulkanDriverTv.setVisibility(View.VISIBLE);
                        binding.settingsVulkanDriverS.setVisibility(View.VISIBLE);
                        break;
                    default:
                        binding.settingsVulkanDriverTv.setVisibility(View.GONE);
                        binding.settingsVulkanDriverS.setVisibility(View.GONE);
                        break;
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        // Wiki hint button
        binding.settingsRenderHintHelpIb.setOnClickListener(v ->
                Navigation.findNavController(v).navigate(R.id.action_settings_to_wiki));

        // Vulkan driver spinner with custom adapter that disables unavailable custom driver
        ArrayAdapter<LauncherPreferences.VulkanDriver> vulkanDriverAdapter =
                new ArrayAdapter<LauncherPreferences.VulkanDriver>(requireContext(),
                        android.R.layout.simple_spinner_dropdown_item,
                        LauncherPreferences.VulkanDriver.values()) {

                    private boolean isCustomDriverAvailable() {
                        AppStorage appStorage = AppStorage.getSingleton();
                        if (appStorage == null) return false;
                        String homePath = appStorage.getHomePath();
                        if (homePath == null || homePath.isEmpty()) return false;
                        return new File(homePath, C.deps.CUSTOM_DRIVER).exists();
                    }

                    @Override
                    public boolean isEnabled(int position) {
                        LauncherPreferences.VulkanDriver item = getItem(position);
                        if (item == LauncherPreferences.VulkanDriver.CUSTOM_DRIVER) {
                            return isCustomDriverAvailable();
                        }
                        return true;
                    }

                    @Override
                    public View getDropDownView(int position, View convertView, ViewGroup parent) {
                        View v = super.getDropDownView(position, convertView, parent);
                        LauncherPreferences.VulkanDriver item = getItem(position);
                        if (item == LauncherPreferences.VulkanDriver.CUSTOM_DRIVER) {
                            v.setAlpha(isCustomDriverAvailable() ? 1f : 0.4f);
                        } else {
                            v.setAlpha(1f);
                        }
                        return v;
                    }
                };

        binding.settingsVulkanDriverS.setAdapter(vulkanDriverAdapter);
        binding.settingsVulkanDriverS.setSelection(
                vulkanDriverAdapter.getPosition(LauncherPreferences.requireSingleton().getVulkanDriver()));

        final boolean[] isInitialVulkanSelection = {true};
        binding.settingsVulkanDriverS.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                LauncherPreferences.VulkanDriver vulkanDriver =
                        (LauncherPreferences.VulkanDriver) parent.getSelectedItem();
                LauncherPreferences.requireSingleton().setVulkanDriver(vulkanDriver);

                if (isInitialVulkanSelection[0]) {
                    isInitialVulkanSelection[0] = false;
                    return;
                }

                showVulkanDriverDialog(vulkanDriver);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        // Resolution scale
        binding.settingsResolutionScaleSb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                binding.settingsResolutionScalePercentTv.setText(
                        getResources().getString(R.string.percentage_format, progress));
                LauncherPreferences.requireSingleton().setRenderScale((float) progress / 100);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        binding.settingsResolutionScaleSb.setProgress(
                (int) (LauncherPreferences.requireSingleton().getRenderScale() * 100));

        // Audio API
        ArrayAdapter<LauncherPreferences.AudioAPI> audioAPIAdapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_dropdown_item, LauncherPreferences.AudioAPI.values());
        binding.settingsAudioApiS.setAdapter(audioAPIAdapter);
        binding.settingsAudioApiS.setSelection(
                audioAPIAdapter.getPosition(LauncherPreferences.requireSingleton().getAudioAPI()));
        binding.settingsAudioApiS.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                LauncherPreferences.AudioAPI audioAPI = (LauncherPreferences.AudioAPI) parent.getSelectedItem();
                LauncherPreferences.requireSingleton().setAudioAPI(audioAPI);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        // JVM args
        binding.settingsJargsEt.setText(LauncherPreferences.requireSingleton().getJvmArgs());
        binding.settingsJargsEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                LauncherPreferences.requireSingleton().setJvmArgs(s.toString().trim());
            }
        });
        binding.settingsJargsInfo.setOnClickListener(v ->
                new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.jvm_args_dialog_title)
                        .setMessage(R.string.jvm_args_dialog_message)
                        .setPositiveButton(R.string.dialog_button_ok, null)
                        .show());

        // Environment variables
        binding.settingsEnvVarsEt.setText(LauncherPreferences.requireSingleton().getEnvVars());
        binding.settingsEnvVarsEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                LauncherPreferences.requireSingleton().setEnvVars(s.toString().trim());
            }
        });
        binding.settingsEnvVarsInfo.setOnClickListener(v ->
                new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.settings_env_vars)
                        .setMessage(R.string.settings_env_vars_dialog_message)
                        .setPositiveButton(R.string.dialog_button_ok, null)
                        .show());

        // FPS overlay
        binding.settingsPerfOverlaySwitch.setChecked(LauncherPreferences.requireSingleton().isShowPerfOverlay());
        binding.settingsPerfOverlaySwitch.setOnCheckedChangeListener((v, isChecked) ->
                LauncherPreferences.requireSingleton().setShowPerfOverlay(isChecked));

        // Debug mode
        binding.settingsDebugSwitch.setChecked(LauncherPreferences.requireSingleton().isDebug());
        binding.settingsDebugSwitch.setOnCheckedChangeListener((v, isChecked) ->
                LauncherPreferences.requireSingleton().setDebug(isChecked));

        // Wi-Fi / unmetered downloads only
        binding.settingsWifiOnlySwitch.setChecked(
                LauncherPreferences.requireSingleton().isWifiOnlyDownloads());
        binding.settingsWifiOnlySwitch.setOnCheckedChangeListener((v, isChecked) ->
                LauncherPreferences.requireSingleton().setWifiOnlyDownloads(isChecked));

        // Performance profile
        LauncherPreferences prefs = LauncherPreferences.requireSingleton();
        long totalRam = PerformanceProfile.totalRamBytes(requireContext());
        int ramGb = (int) Math.round(totalRam / (1024d * 1024 * 1024));
        PerformanceProfile recommended = PerformanceProfile.recommend(totalRam);
        binding.settingsPerfRecommendedTv.setText(getString(R.string.perf_profile_recommended,
                getString(recommended.labelResId()), ramGb,
                getString(PerformanceProfile.isAdrenoDevice()
                        ? R.string.perf_gpu_adreno : R.string.perf_gpu_other)));

        final boolean[] applyingProfile = {false};
        binding.settingsPerfProfileRg.setOnCheckedChangeListener((group, checkedId) -> {
            if (applyingProfile[0]) return;
            PerformanceProfile profile = null;
            if (checkedId == R.id.settings_perf_performance_rb) {
                profile = PerformanceProfile.PERFORMANCE;
            } else if (checkedId == R.id.settings_perf_balanced_rb) {
                profile = PerformanceProfile.BALANCED;
            } else if (checkedId == R.id.settings_perf_quality_rb) {
                profile = PerformanceProfile.QUALITY;
            }
            if (profile == null) return;

            profile.apply(requireContext(), prefs);

            // Refresh every control the profile may have changed.
            binding.settingsRendererS.setSelection(
                    rendererArrayAdapter.getPosition(prefs.getRenderer()));
            isInitialVulkanSelection[0] = true;
            binding.settingsVulkanDriverS.setSelection(
                    vulkanDriverAdapter.getPosition(prefs.getVulkanDriver()));
            binding.settingsResolutionScaleSb.setProgress(
                    (int) (prefs.getRenderScale() * 100));
            binding.settingsJargsEt.setText(prefs.getJvmArgs());
            binding.settingsEnvVarsEt.setText(prefs.getEnvVars());
            binding.settingsDebugSwitch.setChecked(prefs.isDebug());
            updatePerfSummary(profile);
        });

        PerformanceProfile current = PerformanceProfile.fromName(prefs.getPerformanceProfile());
        applyingProfile[0] = true;
        if (current == PerformanceProfile.PERFORMANCE) {
            binding.settingsPerfProfileRg.check(R.id.settings_perf_performance_rb);
        } else if (current == PerformanceProfile.QUALITY) {
            binding.settingsPerfProfileRg.check(R.id.settings_perf_quality_rb);
        } else if (current == PerformanceProfile.BALANCED) {
            binding.settingsPerfProfileRg.check(R.id.settings_perf_balanced_rb);
        }
        applyingProfile[0] = false;
        updatePerfSummary(current);

        // Controller config
        binding.settingsControllerConfigMb.setOnClickListener(v ->
                Navigation.findNavController(v).navigate(R.id.action_settings_to_controller_config));
    }

    private void updatePerfSummary(PerformanceProfile profile) {
        if (binding == null) return;
        if (profile == null) {
            binding.settingsPerfSummaryTv.setText(R.string.perf_profile_none);
            return;
        }
        LauncherPreferences prefs = LauncherPreferences.requireSingleton();
        int heapGb = PerformanceProfile.heapGbFor(
                PerformanceProfile.totalRamBytes(requireContext()), profile);
        binding.settingsPerfSummaryTv.setText(getString(R.string.perf_profile_applied_summary,
                getString(profile.labelResId()), prefs.getRenderer().name(),
                (int) (prefs.getRenderScale() * 100), heapGb + "g"));
    }

    private void showVulkanDriverDialog(LauncherPreferences.VulkanDriver driver) {
        int titleRes = 0, messageRes = 0;
        switch (driver) {
            case FREEDRENO:
                titleRes = R.string.vulkan_driver_freedreno;
                messageRes = R.string.vulkan_driver_freedreno_message;
                break;
            case FREEDRENO_8XX_Expr:
                titleRes = R.string.vulkan_driver_freedreno_8xx_title;
                messageRes = R.string.vulkan_driver_freedreno_8xx_message;
                break;
            case FREEDRENO_840_v26:
                titleRes = R.string.vulkan_driver_freedreno_840_title;
                messageRes = R.string.vulkan_driver_freedreno_840_message;
                break;
            case TURNIP_bbdd688:
                titleRes = R.string.vulkan_driver_turnip_bbdd688_title;
                messageRes = R.string.vulkan_driver_turnip_bbdd688_message;
                break;
            case TURNIP_bbdd688_8gen2:
                titleRes = R.string.vulkan_driver_turnip_8gen2_title;
                messageRes = R.string.vulkan_driver_turnip_8gen2_message;
                break;
            case Turnip_25_1_3_GMEM:
                titleRes = R.string.vulkan_driver_turnip_gmem_title;
                messageRes = R.string.vulkan_driver_turnip_gmem_message;
                break;
            default:
                return;
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(titleRes)
                .setMessage(messageRes)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .show();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onPause() {
        super.onPause();
        LauncherPreferences.requireSingleton().saveToPreferences();
    }
}
