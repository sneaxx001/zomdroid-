> [!IMPORTANT]
> This fork is archived and no longer maintained. Use [udarmolota/zomdroid](https://github.com/udarmolota/zomdroid) instead.

# Zomdroid-

**Zomdroid-* is a launcher for [Project Zomboid](https://projectzomboid.com) on mobile Android devices.*

> [!NOTE]
> This application is **not developed by The Indie Stone** and is **not affiliated with them** in any way.

## Features

- Supports **Project Zomboid Build 41** (tested on 41.78.7) and **Build 42** (including fat-jar 42.12+ and 42.20–42.23 layouts)
- **GOG support**: install directly from a GOG Linux offline installer (`.sh`) or a ZIP containing one — the installer's game payload is extracted in place, no manual repacking needed
- Supports **Lua mods**
- Supports **external controllers** with remapping and input preview
- Supports **multiplayer** (direct IP connect, no Steam relay)
- **One-click install from a direct link**: paste a link to your own Linux game `.zip` (or GOG `.sh`) on the new-instance screen — the launcher downloads it (resumable) and installs the game. No game files are shipped or hosted by this project; you must own a licensed copy.
- **Per-instance settings & tools**: override renderer, Vulkan driver, heap, render scale, audio API and FPS overlay for a single instance; automatic pre-launch save backups (keeps the last 5); manual save backup/restore and full instance export/import (saves, options.ini, mods, approvals and settings — never game files); in-place repair; and a diagnostics report you can share.
- **Download manager**: cancel/resume game downloads (`.part` resume), optional Wi-Fi/unmetered-only downloads, and a pre-download free-space check. In-app updates download the release APK and hand it to Android's package installer.
- **Mod Marketplace (Build 41 & 42)**: an in-app catalog that switches automatically to the instance build, installs any mod in one tap, and downloads missing dependencies (including transitive ones) automatically. The catalog is bundled and refreshes from `marketplace/catalog.json` without an app update; mods are downloaded from their authors' public sources.
- **Mod manager 2.0**: enable/disable/delete mods, add a mod from a direct link, and see missing-dependency, duplicate-ID and Workshop-ID warnings from `mod.info`. Build 41 does not install or load Java mods (ZombieBuddy/ZBBetterFPS).
- **Bundled Java mods (Build 42 only)**: ZombieBuddy (loaded as a `-javaagent` from the game folder, per the official Linux install method), ZBBetterFPS ("Better FPS", assembled from the author's GitHub repo with pre-seeded `~/.zombie_buddy/mod_approvals.json`), and Project Viewpoint via Workshop `.zip` import from the instance menu (optional, off by default, heavy on mobile GPUs). Build 41 instances do not install or load the Java agent. The "Add mod…" menu entry opens the file picker in the Download folder and imports the selected mod archive into the instance automatically.

[Discord](https://discord.gg/dv28MgtaNn)

## System requirements

- Android 11
- 3GB of free RAM (usually achievable on devices with at least 5-6GB of total RAM)
- 10-15 GB of free internal storage for downloading and installing the game

## Roadmap

Planned features in order of priority:
 UI refinement, Google Play release.

 request features on discord: @etonedemid or my mail etonedemid@gmail.com

## Prebuilt binaries and JARs

Prebuilt binaries and JARs are located in the `app/src/main/assets/dependencies` folder,
**except** for **Box64** and **GLFW**, which are built alongside the Zomdroid APK.

All Zomdroid dependencies—**except Box64 and GLFW**—can be either:
- Built from the [zomdroid-dependencies](https://github.com/liamelui/zomdroid-dependencies) repository
  (Mesa, LWJGL, Assimp, JNIWrapper, GL4ES, zomdroid-agent), or
- Downloaded from official sources (FMOD, standard GNU/Linux libraries, JRE from PojavLauncherTeam, SQLite JDBC)

phone

## Supporting Development

**Huge thanks to @Vannyk for supporting!**

This is an independent project, Donate if you wish!

[Ko-fi](https://ko-fi.com/etonedemid)

## Feedback

Please report issues or suggest features via GitHub Issues

## Credits & Third-Party Sources

- [Zomdroid](https://github.com/liamelui/zomdroid) - the base of the project

- [OpenJDK](https://github.com/openjdk/jdk) (Android port by [PojavLauncherTeam](https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch)) - Used as the Java backend

- [Box64](https://github.com/ptitSeb/box64) - Used as the emulation backend

- [GL4ES](https://github.com/ptitSeb/gl4es) - Used as the rendering backend

- [Mesa](https://gitlab.freedesktop.org/mesa/mesa) - Used as the rendering backend (Zink, Freedreno/Turnip Vulkan drivers; driver libraries and the JRE 21/25 bundles are taken from the [udarmolota/zomdroid](https://github.com/udarmolota/zomdroid) release builds, which package the PojavLauncherTeam OpenJDK builds)

- [ByteBuddy](https://github.com/raphw/byte-buddy) - Used for java agent creation and runtime code generation

- [ANTLR](https://github.com/antlr/antlr4) - Used for shader parsing and lexing

- [GLFW](https://github.com/glfw/glfw) - Library for OpenGL, OpenGL ES and Vulkan development on the desktop (required by Project Zomboid)

- [LWJGL](https://github.com/LWJGL/lwjgl3) - Java game library (required by Project Zomboid)

- [Assimp](https://github.com/assimp/assimp) - Asset loading library (required by Project Zomboid)

- [FMOD](https://www.fmod.com/) (proprietary) - Audio library (required by Project Zomboid)

- [SQLite JDBC](https://github.com/xerial/sqlite-jdbc) - Library for accessing and creating SQLite database files in Java (required by Project Zomboid)

- [liblinkernsbypass](https://github.com/bylaws/liblinkernsbypass) - Library that provides access to the hidden linker namespace functionality on Android 9+

- [Winlator](https://github.com/brunodev85/winlator), [Termux](https://github.com/termux/termux-app), and [PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher) - Served as inspiration and guidance

