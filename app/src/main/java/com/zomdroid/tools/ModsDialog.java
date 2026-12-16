package com.zomdroid.tools;

import android.content.Intent;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.zomdroid.FileUtils;
import com.zomdroid.InstallerService;
import com.zomdroid.R;
import com.zomdroid.game.GameInstance;
import com.zomdroid.mods.ModPack;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Mod manager UI shared by the launcher popup and the per-instance settings screen.
 * Lists mods with enable/disable switches, delete, missing-dependency / duplicate-ID
 * warnings and Workshop IDs from mod.info.
 */
public final class ModsDialog {
    private ModsDialog() {
    }

    public static void show(Fragment fragment, GameInstance gameInstance, Runnable onChanged) {
        LinearLayout container = new LinearLayout(fragment.requireContext());
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(fragment, 20);
        container.setPadding(padding, padding / 2, padding, 0);
        boolean anyRow = false;
        if (!gameInstance.isBuild42()) {
            TextView noteTv = new TextView(fragment.requireContext());
            noteTv.setText(R.string.mods_require_b42);
            noteTv.setPadding(0, 0, 0, dp(fragment, 8));
            container.addView(noteTv);
        }

        File zbJar = new File(gameInstance.getZombieBuddyJarPath());
        File zbDisabled = new File(gameInstance.getZombieBuddyJarPath() + ".disabled");
        if (zbJar.exists() || zbDisabled.exists()) {
            anyRow = true;
            LinearLayout row = modRow(fragment, container,
                    fragment.getString(R.string.mod_zombiebuddy_title));
            MaterialSwitch toggle = rowSwitch(fragment, row, zbJar.exists());
            toggle.setOnCheckedChangeListener((button, isChecked) -> {
                File from = isChecked ? zbDisabled : zbJar;
                File to = isChecked ? zbJar : zbDisabled;
                //noinspection ResultOfMethodCallIgnored
                from.renameTo(to);
                if (onChanged != null) onChanged.run();
            });
        }

        File modsDir = new File(gameInstance.getModsPath());
        File[] rawMods = modsDir.listFiles((dir, name) ->
                new File(dir, name).isDirectory() && !name.equals(".import_tmp"));
        if (rawMods != null) {
            Arrays.sort(rawMods, Comparator.comparing(File::getName));

            Set<String> enabledIds = new HashSet<>();
            Map<String, Integer> idCounts = new HashMap<>();
            for (File modDir : rawMods) {
                if (modDir.getName().endsWith(".disabled")) continue;
                enabledIds.add(modDir.getName());
                String id = ModPack.readModInfoValue(new File(modDir, "mod.info"), "id");
                if (id != null && !id.trim().isEmpty()) {
                    String norm = normalizeId(id);
                    enabledIds.add(norm);
                    idCounts.merge(norm, 1, Integer::sum);
                }
            }

            for (File modDir : rawMods) {
                anyRow = true;
                final String folderName = modDir.getName();
                final boolean initiallyDisabled = folderName.endsWith(".disabled");
                final String baseName = initiallyDisabled
                        ? folderName.substring(0, folderName.length() - ".disabled".length())
                        : folderName;
                final boolean[] disabled = {initiallyDisabled};

                File modInfo = new File(modDir, "mod.info");
                String infoName = ModPack.readModInfoValue(modInfo, "name");
                String display = infoName != null && !infoName.trim().isEmpty()
                        ? infoName.trim() : baseName;
                LinearLayout row = modRow(fragment, container, display);
                MaterialSwitch toggle = rowSwitch(fragment, row, !initiallyDisabled);
                toggle.setOnCheckedChangeListener((button, isChecked) -> {
                    File current = new File(modsDir, baseName + (disabled[0] ? ".disabled" : ""));
                    disabled[0] = !isChecked;
                    File target = new File(modsDir, baseName + (disabled[0] ? ".disabled" : ""));
                    if (!current.getAbsolutePath().equals(target.getAbsolutePath())) {
                        //noinspection ResultOfMethodCallIgnored
                        current.renameTo(target);
                    }
                    if (onChanged != null) onChanged.run();
                });
                ImageButton deleteIb = new ImageButton(fragment.requireContext());
                deleteIb.setImageResource(R.drawable.mt_icon_delete);
                deleteIb.setBackground(null);
                deleteIb.setContentDescription(fragment.getString(R.string.game_instance_delete));
                row.addView(deleteIb);
                deleteIb.setOnClickListener(v -> new MaterialAlertDialogBuilder(fragment.requireContext())
                        .setTitle(R.string.dialog_title_delete_mod)
                        .setMessage(fragment.getString(R.string.dialog_delete_mod_message, display))
                        .setPositiveButton(R.string.dialog_button_confirm, (d, w) -> {
                            File target = new File(modsDir, baseName + (disabled[0] ? ".disabled" : ""));
                            FileUtils.deleteDirectory(target);
                            if (onChanged != null) onChanged.run();
                            show(fragment, gameInstance, onChanged);
                        })
                        .setNegativeButton(R.string.dialog_button_cancel, null)
                        .show());

                if (modInfo.isFile() && !disabled[0]) {
                    List<String> notes = new ArrayList<>();
                    String id = ModPack.readModInfoValue(modInfo, "id");
                    if (id != null && !id.trim().isEmpty()
                            && idCounts.getOrDefault(normalizeId(id), 0) > 1) {
                        notes.add(fragment.getString(R.string.mods_duplicate_id, id.trim()));
                    }
                    for (String requireValue : ModPack.readModInfoValues(modInfo, "require")) {
                        for (String part : requireValue.split(",")) {
                            String dep = part.trim();
                            while (dep.startsWith("\\")) dep = dep.substring(1).trim();
                            if (dep.isEmpty()) continue;
                            if (!enabledIds.contains(dep) && !enabledIds.contains(normalizeId(dep))) {
                                notes.add(fragment.getString(R.string.mods_missing_dependency, dep));
                            }
                        }
                    }
                    String workshopId = ModPack.readModInfoValue(modInfo, "workshopid");
                    if (workshopId != null && !workshopId.trim().isEmpty()) {
                        notes.add(fragment.getString(R.string.mods_workshop_id, workshopId.trim()));
                    }
                    if (!notes.isEmpty()) {
                        TextView infoTv = new TextView(fragment.requireContext());
                        infoTv.setText(String.join("\n", notes));
                        infoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                        infoTv.setPadding(0, 0, 0, dp(fragment, 6));
                        container.addView(infoTv);
                    }
                }
            }
        }

        if (!anyRow) {
            TextView emptyTv = new TextView(fragment.requireContext());
            emptyTv.setText(R.string.mods_manage_empty);
            container.addView(emptyTv);
        }

        MaterialButton addLink = new MaterialButton(fragment.requireContext());
        addLink.setText(R.string.game_instance_import_mod_url);
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        linkParams.topMargin = dp(fragment, 12);
        container.addView(addLink, linkParams);
        addLink.setOnClickListener(v -> showAddFromLink(fragment, gameInstance));

        new MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.mods_manage_title)
                .setView(container)
                .setPositiveButton(R.string.dialog_button_ok, null)
                .show();
    }

    /** Prompts for a direct mod ZIP link and imports it through InstallerService. */
    public static void showAddFromLink(Fragment fragment, GameInstance gameInstance) {
        EditText urlEt = new EditText(fragment.requireContext());
        urlEt.setHint(R.string.mod_url_hint);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int padding = dp(fragment, 20);
        urlEt.setPadding(padding, padding / 2, padding, padding / 2);
        new MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.dialog_title_mod_from_link)
                .setView(urlEt)
                .setPositiveButton(R.string.dialog_button_ok, (dialog, which) -> {
                    String url = urlEt.getText().toString().trim();
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        Toast.makeText(fragment.requireContext(), R.string.download_url_invalid,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Intent intent = new Intent(fragment.requireContext(), InstallerService.class);
                    intent.putExtra(InstallerService.EXTRA_COMMAND,
                            InstallerService.Task.DOWNLOAD_MOD_URL.ordinal());
                    intent.putExtra(InstallerService.EXTRA_GAME_INSTANCE_NAME, gameInstance.getName());
                    intent.putExtra(InstallerService.EXTRA_DOWNLOAD_URL, url);
                    fragment.requireContext().startForegroundService(intent);
                })
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show();
    }

    private static String normalizeId(String id) {
        String s = id == null ? "" : id.trim();
        while (s.startsWith("\\")) s = s.substring(1).trim();
        return s.toLowerCase(Locale.ROOT);
    }

    private static int dp(Fragment fragment, int value) {
        return (int) (value * fragment.requireContext().getResources().getDisplayMetrics().density);
    }

    private static LinearLayout modRow(Fragment fragment, LinearLayout container, String name) {
        LinearLayout row = new LinearLayout(fragment.requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView nameTv = new TextView(fragment.requireContext());
        nameTv.setText(name);
        nameTv.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(nameTv);
        container.addView(row);
        return row;
    }

    private static MaterialSwitch rowSwitch(Fragment fragment, LinearLayout row, boolean checked) {
        MaterialSwitch toggle = new MaterialSwitch(fragment.requireContext());
        toggle.setChecked(checked);
        row.addView(toggle);
        return toggle;
    }
}
