package com.zomdroid.game;

import com.zomdroid.AppStorage;
import com.zomdroid.C;
import com.zomdroid.FileUtils;

import java.io.File;
import java.nio.file.FileSystemException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.StringJoiner;

public class GameInstance {
    private static final String INSTANCES_ROOT_DIR_NAME = "instances";
    public static final String GAME_FILES_DIR_NAME = "game";

    private String name;
    private String buildVersion;
    private String homePath;
    private boolean installationFinished = false;
    private String[] classPath;
    private String[] extraClassPath;
    private String[] libraryPath;
    private String[] libraryPathForEmulation;
    private String fmodLibraryPath;
    private String[] extraJvmArgs;
    private String[] args;
    private String mainClassName;
    private String javaAgentPath;
    private String javaAgentArgs;
    private String presetName;
    // Set from the archive layout during installation and persisted with the instance. This is
    // intentionally separate from the broad "Build 42.12+" preset so build-specific workarounds
    // can be gated at the 42.20 packaging/runtime boundary.
    private boolean build4220Plus = false;
    // Per-instance overrides set automatically at creation time (or via the
    // instance menu). Null/empty means "fall back to the global preference".
    private String rendererOverride;
    private String vulkanDriverOverride;
    private String heapOverride;
    private Float renderScaleOverride;
    private String audioApiOverride;
    private Boolean perfOverlayOverride;
    private Boolean autoBackupEnabled;

    public GameInstance(String name, InstallationPreset preset) throws FileSystemException {
        this.name = name;
        this.buildVersion = preset.buildVersion;
        makeDirs();
        this.classPath = preset.classPathArray;
        this.extraClassPath = preset.extraJars;
        this.libraryPath = preset.libraryPathArray;
        this.libraryPathForEmulation = preset.libraryPathForEmulationArray;
        this.fmodLibraryPath = preset.fmodLibraryPath;
        this.extraJvmArgs = preset.extraJvmArgs;
        this.args = preset.args;
        this.mainClassName = preset.mainClassName;
        this.javaAgentPath = preset.javaAgentPath;
        this.javaAgentArgs = preset.javaAgentArgs;
        this.presetName = preset.name;
    }

    /**
     * Re-points this instance at another preset. Used once the game files are on disk and say
     * which build they are, when the archive could not: a GOG installer is a ZIP behind a shell
     * script, and a ZIP of installers shows nothing but .sh names.
     */
    public void applyPreset(InstallationPreset preset) {
        this.buildVersion = preset.buildVersion;
        this.classPath = preset.classPathArray;
        this.extraClassPath = preset.extraJars;
        this.libraryPath = preset.libraryPathArray;
        this.libraryPathForEmulation = preset.libraryPathForEmulationArray;
        this.fmodLibraryPath = preset.fmodLibraryPath;
        this.extraJvmArgs = preset.extraJvmArgs;
        this.args = preset.args;
        this.mainClassName = preset.mainClassName;
        this.javaAgentPath = preset.javaAgentPath;
        this.javaAgentArgs = preset.javaAgentArgs;
        this.presetName = preset.name;
    }

    private static String buildHomePath(String name) {
        return AppStorage.requireSingleton().getHomePath() + "/" + INSTANCES_ROOT_DIR_NAME + "/" + name;
    }

    public static boolean isValidName(String name) {
        return FileUtils.isValidFilenameStrict(name);
    }

    public static boolean isUniqueName(String name) {
        return !new File(buildHomePath(name)).exists();
    }

    public String getName() {
        return this.name;
    }

    public String getBuildVersion() {
        return this.buildVersion;
    }

    public String getPresetName() {
        return this.presetName;
    }

    /**
     * Fills metadata fields that instances saved by launcher versions before 1.11.0 do not have.
     * {@code buildVersion} and {@code presetName} were introduced with the GOG/Build 42 work;
     * without them every patch gated on {@code "42".equals(getBuildVersion())} would skip
     * upgraded instances.
     *
     * @return true when anything was filled in and preferences should be written back
     */
    public boolean migrateLegacyMetadata() {
        boolean changed = false;
        if (this.buildVersion == null || this.buildVersion.isEmpty()) {
            File gameDir = new File(getGamePath());
            InstallationPreset detected = PresetManager.detectFromGameDir(gameDir);
            int idx = detected == null ? -1 : PresetManager.getPresets().indexOf(detected);
            boolean legacy42 = hasImguiJar();
            int target;
            if (idx == PresetManager.PRESET_BUILD_42_12) {
                target = PresetManager.PRESET_BUILD_42_12;
            } else if (legacy42 || idx == PresetManager.PRESET_BUILD_42) {
                target = PresetManager.PRESET_BUILD_42;
            } else {
                target = PresetManager.PRESET_BUILD_41;
            }
            applyPreset(PresetManager.getPresets().get(target));
            changed = true;
        }
        if (this.presetName == null || this.presetName.isEmpty()) {
            this.presetName = "41".equals(this.buildVersion) ? "Build 41" : "Build 42";
            changed = true;
        }
        return changed;
    }

    private boolean hasImguiJar() {
        if (this.classPath == null) return false;
        for (String jar : this.classPath) {
            if (jar.startsWith("imgui-binding")) return true;
        }
        return false;
    }

    public String getHomePath() {
        return this.homePath;
    }

    /**
     * Rewrites {@code homePath} to the canonical spelling {@link AppStorage#getHomePath()} hands
     * out today. Same directory before and after - only the recorded string changes. Returns true
     * when it changed, so the caller knows to persist.
     *
     * <p>Left alone when the directory is not there: a path that cannot be resolved is more likely
     * an instance whose files are gone than one worth rewriting, and rewriting it would only hide
     * that.
     */
    public boolean normalizeHomePath() {
        if (this.homePath == null) return false;
        try {
            File dir = new File(this.homePath);
            if (!dir.exists()) return false;
            String resolved = dir.getCanonicalPath();
            if (resolved.equals(this.homePath)) return false;
            this.homePath = resolved;
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    public String getGamePath() {
        return this.homePath + "/" + GAME_FILES_DIR_NAME;
    }

    public String getModsPath() {
        return this.homePath + "/Zomboid/mods";
    }

    public String getZombieBuddyJarPath() {
        return getGamePath() + "/" + C.deps.ZOMBIE_BUDDY_JAR_FILENAME;
    }

    public boolean hasZombieBuddy() {
        return new File(getZombieBuddyJarPath()).exists();
    }

    public boolean isBuild42() {
        if (this.buildVersion != null && !this.buildVersion.isEmpty()) {
            return "42".equals(this.buildVersion);
        }
        // Legacy persisted instances predate buildVersion: Build 42 is the one
        // whose class path carries imgui-binding.
        for (String jar : this.classPath) {
            if (jar.startsWith("imgui-binding")) return true;
        }
        return false;
    }

    public String getRendererOverride() {
        return rendererOverride;
    }

    public void setRendererOverride(String rendererOverride) {
        this.rendererOverride = rendererOverride;
    }

    public String getVulkanDriverOverride() {
        return vulkanDriverOverride;
    }

    public void setVulkanDriverOverride(String vulkanDriverOverride) {
        this.vulkanDriverOverride = vulkanDriverOverride;
    }

    public String getHeapOverride() {
        return heapOverride;
    }

    public void setHeapOverride(String heapOverride) {
        this.heapOverride = heapOverride;
    }

    public Float getRenderScaleOverride() {
        return renderScaleOverride;
    }

    public void setRenderScaleOverride(Float renderScaleOverride) {
        this.renderScaleOverride = renderScaleOverride;
    }

    public String getAudioApiOverride() {
        return audioApiOverride;
    }

    public void setAudioApiOverride(String audioApiOverride) {
        this.audioApiOverride = audioApiOverride;
    }

    public Boolean getPerfOverlayOverride() {
        return perfOverlayOverride;
    }

    public void setPerfOverlayOverride(Boolean perfOverlayOverride) {
        this.perfOverlayOverride = perfOverlayOverride;
    }

    /** Automatic pre-launch backup of the instance's saves is on unless explicitly disabled. */
    public boolean isAutoBackupEnabled() {
        return autoBackupEnabled == null || autoBackupEnabled;
    }

    public void setAutoBackupEnabled(boolean enabled) {
        this.autoBackupEnabled = enabled;
    }

    public String getLdLibraryPathForEmulation() {
        StringJoiner joiner = new StringJoiner(":");
        for (String path : this.libraryPathForEmulation) {
            joiner.add(AppStorage.requireSingleton().getHomePath() + "/" + path);
        }
        return joiner + ":.";
    }

    public String getFmodLibraryPath() {
        return fmodLibraryPath;
    }

    public String getJavaLibraryPath() {
        StringJoiner libsJoiner = new StringJoiner(":");
        for (String path : this.libraryPath) {
            // Build 42.20+ embeds LWJGL 3.4.1 Java classes. Keep the broad
            // Build 42.12+ preset compatible with older releases, but substitute
            // the matching Android core natives once the 42.20+ layout is detected.
            if (this.build4220Plus && C.deps.LIBS_LWJGL_336.equals(path)) {
                path = C.deps.LIBS_LWJGL_341;
            }
            libsJoiner.add(AppStorage.requireSingleton().getHomePath() + "/" + path);
        }
        return libsJoiner.toString();
    }

    public ArrayList<String> getJvmArgsAsList() {
        ArrayList<String> jvmArgsList = new ArrayList<>();
        jvmArgsList.add("-Duser.home=" + this.homePath);
        jvmArgsList.add("-Djava.io.tmpdir=" + AppStorage.requireSingleton().getCachePath());

        jvmArgsList.add("-Djava.library.path=" + getJavaLibraryPath() + ":.");
        // LWJGL's hash self-check compares loaded natives against hashes of
        // official builds baked into the game jars. Our Android natives are
        // self-built for bionic, so the check can never pass and only spams
        // version errors into every session log. Disable it with LWJGL's switch.
        jvmArgsList.add("-Dorg.lwjgl.util.NoHashChecks=true");
        // The game only ships ImGui's x86_64 native; point imgui-java at our
        // bundled ARM64 build so -imgui windows and mods that draw with it work.
        jvmArgsList.add("-Dimgui.library.path=" + AppStorage.requireSingleton().getHomePath()
                + "/" + C.deps.LIBS_ANDROID_ARM64_v8a);

        StringJoiner jarsJoiner = new StringJoiner(":");
        for (String path : this.extraClassPath) {
            jarsJoiner.add(AppStorage.requireSingleton().getHomePath() + "/" + path);
        }
        String classPathArg = "-Djava.class.path=" + String.join(":", this.classPath) + ":" + jarsJoiner;
        // Build 42.12+ ships its classes in projectzomboid.jar; we unpack it and
        // run from the folder, which stays first on the class path. The jar goes
        // last for the one class the folder no longer has (see CoreFromGameJar).
        if (new File(getGamePath(), "projectzomboid.jar").isFile()) {
            classPathArg += ":projectzomboid.jar";
        }
        jvmArgsList.add(classPathArg);

        jvmArgsList.addAll(Arrays.asList(this.extraJvmArgs));

        if (!this.javaAgentPath.isEmpty()) {
            StringBuilder agentBuilder = new StringBuilder();
            agentBuilder.append("-javaagent:").append(AppStorage.requireSingleton().getHomePath() + "/" + this.javaAgentPath);
            if (!this.javaAgentArgs.isEmpty()) {
                agentBuilder.append("=").append(this.javaAgentArgs);
            }
            jvmArgsList.add(agentBuilder.toString());
        }

        // ZombieBuddy (Linux method): loaded as an additional Java agent when
        // its jar is present in the game directory. Java mods such as
        // ZBBetterFPS / Project Viewpoint are then picked up by ZombieBuddy
        // itself from the mods folder.
        File zombieBuddyJar = new File(getZombieBuddyJarPath());
        if (isBuild42() && zombieBuddyJar.exists()) {
            jvmArgsList.add("-javaagent:" + zombieBuddyJar.getAbsolutePath());
        }

        return jvmArgsList;
    }

    public String[] getClassPathArray() {
        return this.classPath;
    }

    public ArrayList<String> getArgsAsList() {
        return new ArrayList<>(Arrays.asList(this.args));
    }

    public String getMainClassName() {
        return this.mainClassName;
    }

    private void makeDirs() throws FileSystemException {
        File homeDir = new File(buildHomePath(this.name));
        if (!homeDir.mkdirs()) {
            throw new FileSystemException("Failed to create instance directory " + homeDir.getAbsolutePath());
        }
        this.homePath = homeDir.getAbsolutePath();

        File gameDir = new File(getGamePath());
        if (!gameDir.mkdirs()) {
            throw new FileSystemException("Failed to create game files directory " + gameDir.getAbsolutePath());
        }
    }

    public boolean isInstallationFinished() {
        return this.installationFinished;
    }

    protected void markInstallationFinished() {
        this.installationFinished = true;
    }

    public boolean hasGameFiles() {
        // New fat-jar structure (42.12+)
        if (new File(getGamePath(), "projectzomboid.jar").isFile()) return true;
        // Old structure (41 / 42.6 - 42.11)
        File mainClassFile = new File(getGamePath() + "/" + getMainClassName() + ".class");
        return mainClassFile.exists();
    }

    public boolean hasFilesForLinux() {
        File pzBulletFile = new File(getGamePath() + "/libPZBullet64.so");
        return pzBulletFile.exists();
    }

    public boolean isBuild4220Plus() {
        return this.build4220Plus;
    }

    public void markBuild4220Plus() {
        this.build4220Plus = true;
    }
}
