# boardgame-kotlin-launcher

One project for every platform shell: the KMP launcher logic, the platform host (HTTP/WS, storage,
plugin loading), the desktop app and the Android app. There is no separate Android wrapper and no
Node.js runtime on the device.

## Layout

```
shared/      :shared        KMP (jvm + androidTarget): update check, download, verify, install
host/        :host          KMP (jvm + android): Ktor CIO server, document store, plugin loading
desktop/     :desktop       JVM app: CLI, process spawn, jpackage/jlink
androidApp/  :android-app   AGP app: WebView + foreground service
spike/                      Phase-1 spike (separate Gradle build, not part of the app)
```

## Status

Implemented:

- `shared/` — **Kotlin Multiplatform** (`jvm` + `androidTarget`): GitHub release lookup, semver update
  checks, checksum verification, atomic install (temp dir → move), zip extraction with path-traversal
  protection, and `CoreResolver` (installed-version scan + optional update). JVM/Android file ops and
  HTTP live in one `jvmSharedMain` source set. Tests cover install, checksum mismatch, release
  parsing, version compare, traversal and resolver behaviour.
- `host/` — `LauncherHost`: Ktor CIO server (`/ws`, `/server-info`, static fronts), file-backed
  document store, injectable `PluginLoader` (`URLClassLoader` on desktop, `DexClassLoader` on
  Android), shared `HttpURLConnection` client, access to the running core for the CLI, and mDNS
  publication (`MdnsAdvertiser` via JmDNS) of `boardgames.local` and `_boardgames._tcp.local`.
- `desktop/` — console launcher: resolves the core via `CoreResolver` (or `CORE_JAR`), optional
  `CHECK_FOR_UPDATES=true`, and a CLI (`game-modules list|add`, `users list`, `users roles add|remove`).
- `android-app/` — foreground service + WebView; extracts the core into
  `<dataDir>/core/<version>/back/core.jar`, game modules and fronts from APK assets, loads plugins
  with `DexClassLoader` (read-only mark), and holds a `MulticastLock` for mDNS publication. Serves the SPA on `127.0.0.1:8080`; WebView is padded by
  system-bar insets (Android 15 edge-to-edge). Bottom **Game** / **Console** tabs switch between the
  SPA and an in-app console that shows host/core logs (including the reachable LAN URLs) and runs the
  same commands as the desktop CLI (`help`, `game-modules list|add`, `users ...`). The Game tab has
  Chrome-style pull-to-refresh when the page is scrolled to the top. On startup the core checks for
  newer game-module releases (Catan, Carcassonne, Ticket to Ride) and installs them; the bundled core
  itself is updated by installing a newer APK.
- `spike/` — the phase-1 plugin/dex/Ktor spike.

Verified on API 37 emulator: core plugin + CAH module loaded from dex, SPA served inside the app,
game created, CAH remote loaded and played (question, hand, Submit); header visible after the inset
fix. Desktop e2e: the 31-step protocol scenario and the CLI commands.

Not implemented yet: app-image/APK signing, updating the core while the app is running, game-module
updates on Android (bundled copy is read-only), iOS/macOS targets.

## Run (development)

```bash
# core and game plugin jars (needed by both targets)
gradle -p ../core :back:jar
gradle -p ../cah :back:jar

# shared tests
gradle :shared:jvmTest

# desktop (uses CORE_JAR, or CHECK_FOR_UPDATES=true to fetch boardgame-kotlin-core)
mkdir -p "$DATA_DIR/games-modules/cah/0.1.0/back"
cp ../cah/back/build/libs/back-0.1.0.jar "$DATA_DIR/games-modules/cah/0.1.0/back/cah-0.1.0.jar"
DATA_DIR=... CORE_JAR=../core/back/build/libs/back-0.1.0.jar gradle :desktop:run

# android (copies fronts and d8-dexes the jars into APK assets)
gradle :android-app:assembleDebug
adb install -r android-app/build/outputs/apk/debug/android-app-debug.apk
adb shell am start -n boardgame.launcher.android/.MainActivity
```

Desktop env: `DATA_DIR`, `PORT`, `CORE_JAR`, `CORE_HOMEPAGE`, `CHECK_FOR_UPDATES`, `FRONT_DIR`, `DEV`,
`DEV_MODULES`, `SKIP_DEFAULT_GAMES`, `NO_CLI`, `MDNS`, `MDNS_HOSTNAME`.
`CHECK_FOR_UPDATES` defaults to **true** outside dev mode; `DEV=true` turns it off unless it is set
explicitly (`true`/`false`).

## mDNS / LAN name

The server is published on the LAN via mDNS by default:

- hostname: `boardgames.local` (`MDNS_HOSTNAME` overrides the label);
- service: `_boardgames._tcp.local` with the server port and `path=/` TXT record;
- desktop URL: `http://boardgames.local:8000` (or the configured `PORT`);
- Android URL: `http://boardgames.local:8080`;
- `MDNS=false` (also `0`, `no`, `off`) disables publication.

If another device already owns `boardgames.local`, JmDNS renames the advertised name (for example
`boardgames-2.local`) and the launcher logs a warning with the actual URL. Resolving `.local` in a
browser requires an mDNS-capable client OS (Windows 10+, macOS/iOS, Linux with Avahi/`nss-mdns`);
UDP 5353 must be allowed by the host firewall. On Android the app holds a `MulticastLock` so
multicast queries reach JmDNS.
CLI: `game-modules list|add <homepage>`, `users list`, `users roles add|remove <userId> <role>`, `help`, `exit`.

## Hot reload (development)

`DEV=true` watches the core jar and the game repositories, and restarts the core when a jar changes:

```bash
# from boardgame-kotlin/launcher (use absolute paths on Windows)
DATA_DIR=../../tmp/dev \
CORE_JAR=../core/back/build/libs/back-0.1.0.jar \
DEV=true gradle :desktop:run

# in another shell, after editing:
gradle -p ../core :back:jar      # -> core restarts
gradle -p ../cah :back:jar       # -> core restarts and reloads the CAH module
npm --prefix ../cah run build-front   # -> assets copied, reload the browser page
```

How it works:

- `CORE_JAR` is only a source: the launcher loads a private copy from `<DATA_DIR>/dev/core`, so Gradle
  can always overwrite the build output.
- Game repositories are auto-detected as siblings of the core repo that have `back/build.gradle.kts`
  and `front/package.json`. Override with `DEV_MODULES=path1;path2`.
- Built jars are mirrored to `<DATA_DIR>/games-modules/<repo>/<version>/back` under a unique file
  name (the version comes from the jar's `version.properties`); the core loads the newest version and
  jar. Fronts are copied from `<repo>/front/dist` to `<DATA_DIR>/games-modules/<repo>/<version>/front`.
- On a jar change the core is shut down and restarted; WebSocket clients get `1001 core reload` and the
  front reconnects automatically (about 1 s). Lobby/game state is read back from storage.
- A front-only change copies the assets without a restart; refresh the page to load the new remote.
- `FRONT_DIR` defaults to `<core repo>/back/public` in dev, so `npm run build-front` is served directly.
- Watch logs start with `[dev]`. A failed sync (e.g. a build still writing the jar) retries; a failed
  reload keeps the previous core.

The core installs its default game modules on start (CAH + the planned games). Update checks are on
by default outside dev mode (`CHECK_FOR_UPDATES=true/false` overrides; `DEV=true` defaults it off),
and `SKIP_DEFAULT_GAMES=1` starts without auto-install (offline/tests).

IntelliJ IDEA: the repository ships shared run configurations in `.idea/runConfigurations`:
**Launcher (dev)** (Gradle task `:desktop:devRun`, which sets `DEV=true`, `DATA_DIR=build/dev-data`,
`CORE_JAR` to the newest core jar, `PORT=8000` and `NO_CLI=1` with the launcher root as working
directory) plus **Build core jar** / **Build CAH jar** for the rebuild → hot-reload loop.
For the interactive CLI run `gradlew :desktop:devRun -PlauncherCli` in a terminal.


## Release packaging

```bash
gradle release             # everything below
gradle desktopRelease      # -> boardgame-launcher-<v>.jar, -desktop.zip, -windows.zip (Windows)
gradle androidRelease      # -> boardgame-launcher-<v>.apk
gradle :desktop:desktopExeZip  # Windows only: Boardgames.exe app-image + bundled JRE
```

The Windows app-image is a portable folder (`build/appimage/Boardgames/Boardgames.exe` with `runtime/`
and `app/`) zipped as `boardgame-launcher-<v>-windows.zip`; it does not need Java installed. The
`--win-console` build shows launcher logs/CLI in a console window.

Desktop does not need the Android SDK or the game repositories. The APK embeds `../core` and
`../cah` outputs (jars plus fronts), so build those first — e.g. run `devBuild` in both repositories.

Release APKs are signed with the debug key by default, so local `androidRelease` builds install on a
device. For a real release key set `BOARDGAME_KEYSTORE` (absolute path),
`BOARDGAME_KEYSTORE_PASSWORD`, `BOARDGAME_KEY_ALIAS` and `BOARDGAME_KEY_PASSWORD`; the debug-signed
APK is for testing, not a store upload.

The release version is resolved from `-PlauncherVersion=…`, `RELEASE_VERSION`, the latest reachable
git tag (`v` stripped), then `0.1.0`. Tag the release before building (or run `git fetch --tags`);
the artifact names and the APK `versionName` follow it automatically.

IntelliJ IDEA: the shared **Build launcher desktop** (`desktopRelease`), **Build launcher exe**
(`:desktop:desktopExeZip`) and **Build launcher android** (`androidRelease`) run configurations are
in `.idea/runConfigurations`.

## Publishing a release

```bash
gradle publishRelease                 # latest release
gradle publishRelease -PghDraft=true  # draft for review
```

Runs `release`, pushes the local `v<version>` tag and creates the GitHub release with generated notes.
The release assets are the executable jar, the desktop zip, the Windows app-image zip (Windows builds)
and the APK. Requires `gh` installed/authenticated, a clean tree at the tagged commit, and an `origin`
remote.

The single jar is the quickest way to run a release (Java 11+):

```bash
java -jar boardgame-launcher-0.1.0.jar
```

It contains the launcher, host, shared KMP (jvm target), API and all runtime dependencies; only the
core/game plugin jars are external (resolved from `<DATA_DIR>/core/<v>/` or downloaded).

The Android release APK embeds the dual-format core/CAH jars and both fronts, d8-dexed by the
`android-app` build. APK signing and `jpackage` app-images are still future work.

Consuming a release: unzip the core asset into `<DATA_DIR>/core/<version>/` and a game asset into
`<DATA_DIR>/games-modules/<name>/<version>/`, then start without `CORE_JAR` — `CoreResolver` picks it up.

## Testing updates locally

Use the fake GitHub server in the workspace (`tools/fake-github.mjs`, documented in
`tools/fake-github.md`):

```bash
node ../../tools/fake-github.mjs --port 8090 \
  --core ../../core/back/build/dist/boardgame-core-0.1.0.zip --core-version 0.2.0 \
  --game cah=../../cah/back/build/dist/cah-0.1.0.zip --game-version cah=0.2.0

CORE_HOMEPAGE=http://127.0.0.1:8090/repos/core CHECK_FOR_UPDATES=true \
  java -jar build/dist/boardgame-launcher-0.1.0.jar
```

Game modules: `game-modules add http://127.0.0.1:8090/repos/cah` from the launcher CLI.

The end-to-end check drives the captured 31-step protocol scenario (requires the workspace `tools/`):

```bash
NO_CLI=1 DATA_DIR=... CORE_JAR=... PORT=8124 java -cp "desktop/build/install/desktop/lib/*" boardgame.launcher.desktop.MainKt
node ../../tools/e2e-kotlin.mjs --port 8124
```

## Notes

- JDK 21 (Gradle 8.11 + AGP 8.7 reject JDK 25).
- `spike/` has its own `settings.gradle.kts` and must not be included by the app build.
- Per-repo releases: the launcher publishes the desktop app-image and the APK; the core plugin comes
  from `boardgame-kotlin-core` releases.
