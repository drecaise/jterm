# Faster startup: JDK 25 and an AOT cache

**Status:** designed, 2026-11-24. Decisions D1–D6 taken the same day (D6 after the MSI finding,
section 3a). Built the same day on `feature/aot-startup`, every package wired in `release.yml`:
- Tested locally, installed and verified with `-XX:AOTMode=on`: **MSI** (Win11 VM, WiX 3.14 as on
  the runner, real per-user install under a second account), **RPM el9 and el10, DEB** (Podman, one
  trained image), **Flatpak** (the CI image in Podman, cache recorded inside `flatpak-builder`,
  bundle installed).
- Measured on the Win11 VM: **~2.0 s → ~1.08 s** until the window appears (S6); first launch after
  install **2.48 s** against 4.5 s for 2.0.0 (S5; the first launches still pay for disk reads and
  Defender's first scan of the new files, no longer for class loading).
- **DMG** tested on the Intel macOS VM (in the desktop session): cache recorded before the re-sign,
  signature valid, jpackage's DMG copy measured losing the jar's time (…672 → …695) and the restore
  putting it back, the launcher in the mounted DMG verified.
- **Snap** tested on an Ubuntu 26.04 desktop VM (snapcraft in LXD, then the job's steps): recorded
  through the installed snap (49.8 MB), packed in with the jar's time kept, the reinstalled snap
  verified. It first needed a fix of an older snap bug: on hosts newer than core24 the snap's
  terminal never started (JNA loaded the host's `libutil.so.1`), now `jna.library.path` points at
  core24 (CLAUDE.md, the Snap paragraph).
- CI, run 45452741945 (`038d911`): **MSI, DMG x64, DMG arm64, Flatpak, Snap, RPM el9, RPM el10
  passed**, each including the check of the installed package. The DEB built, but its check failed
  in jpackage's postinst (the minimal image has no system menu folders for `xdg-desktop-menu`):
  fixed in `d54340b` and verified in the same image locally. Earlier runs found the jpackage
  version mismatch between Linux jobs (all now fetch the newest Temurin) and the snap bug.
- S1 answered: the Windows runner has a desktop session (cache recorded in 17 s). Open: S4 (JDK 25
  warnings with SSH, SFTP, RDP in daily use).

**Trigger:** the Windows MSI starts slowly on the user's work laptop. The first idea was to load the
RDP classes on demand. The measurements below show RDP is already loaded on demand, and that the
time goes into loading and linking about 5,300 classes. An AOT cache removes most of that work.

## Measurements

### What loads at startup (Linux, `-Xlog:class+load`, empty config)

About 5,300 classes load. Of those, 228 are jterm's own and **6 are RDP**:

| Class | Why it loads | Worth changing? |
|---|---|---|
| `RdpSessionConfig` | Jackson needs the subtype to read `sessions.json` | No, it's required |
| `SmartCardReadersEditor`, `SharedFoldersEditor` | Bytecode verification of `SessionSidebar`, which builds the RDP dialog inline | ~1 ms |
| `RdpDropHandler` | Wired into every grid by `TabPane.wireGrid` | Negligible |
| `OpenH264`, `OpenH264$Asset` | Deliberate check at startup for a newer codec (`MainWindow.show`, one small file read) | No |

`MainWindow.rdpServices()` already creates everything RDP the first time an RDP session is used
(known hosts, helper lookup). Making more of RDP lazy would save under 5 ms, so it isn't pursued.

Classes loaded per library: Jackson 539, jsvg 317, FlatLaf 248, JediTerm 173. Time per phase on
Linux, measured in a throwaway harness with each phase timed on first use:

| Phase | ms |
|---|---|
| AWT toolkit and `GraphicsEnvironment` | ~50 |
| `FontResources.register` (3.7 MB Nerd font: ~70 parsing, ~30 registering) | ~100 |
| First use of Jackson (`JsonStore`'s `ObjectMapper`) | ~85 |
| `ThemeManager.install` (FlatLaf) | ~55–70 |
| `new MainWindow()` | ~80 |
| `show()` (sidebar, menus, first SVG render at 65 ms of which ~57 is jsvg loading classes, first terminal + pty) | ~280 |

Almost all of this is one-time class loading and linking. A second `AppIcon.images()` takes 8 ms.

### Startup time

Time until the main window appears, typical value over 5 launches (the first launch is separate):

| Configuration | Linux (dev box) | Win11 VM |
|---|---|---|
| Installed 2.0.0 MSI (time until startup finished) | — | 1,650–1,750 (**4,500 on the first launch after install**) |
| JDK 21, full JDK, no archive | ~700 | ~1,570 |
| JDK 21 + AppCDS (dynamic archive) | ~450 | ~1,060 |
| JDK 25, full JDK, no archive | — | ~1,530 |
| **JDK 25 + AOT cache** (`-XX:AOTCacheOutput`, one-step training) | — | **~900** (1,145 on its first run) |
| JDK 25 jpackage app image, no cache | — | ~2,000 |
| **JDK 25 jpackage app image + AOT cache** (through `jterm.exe`) | — | **~1,080** |

The JDK upgrade alone doesn't help; the cache does. The AOT cache beats JDK 21's AppCDS by ~160 ms
because it also stores classes already linked (JEP 483). A jpackage runtime ships **no CDS archive at
all** (`runtime\bin\server` holds only `jvm.dll`, checked on the installed 2.0.0), so not even the
JDK's own classes come from an archive today.

The 4.5 s first launch is most likely disk reads and Defender scanning a new 22 MB jar plus a
120 MB `modules` file. The cache doesn't remove that, and a 50 MB cache file is one more new file to
scan (see S5).

## Decisions

- **D1: Move to JDK 25 everywhere.** `maven.compiler.release` 25, every CI job, Flatpak, Snap.
  Developers, CI and every package then use one JDK. The fat jar then needs JDK 25 to run.
- **D2: Use an AOT cache** (JEP 483/514/515), not JDK 21's AppCDS.
- **D3: Training ends through an in-app switch.** External closing turned out to be unreliable on
  Windows (spike, below).
- **D4: Training covers startup only:** window, sidebar, first local terminal. Every class in the
  cache is loaded at startup, so a broader training run would preload RDP and dialog classes on
  every launch. That goes against the point of on-demand loading.
- **D5: Windows first, but no release until every package has the cache at the same level:** MSI,
  DMG (both architectures), RPM el9/el10, DEB, Flatpak, Snap.
- **D6: The MSI restores the jar's time with a custom action** (section 3a).

## Design

### 1. JDK 25

- `pom.xml`: `maven.compiler.release` 25. Every `setup-java` in `release.yml` and the other
  workflows: `java-version: '25'`.
- Flatpak: `org.freedesktop.Sdk.Extension.openjdk25` (on Flathub for the 25.08 runtime, checked
  2026-11-24). It changes in two places in the manifest (`sdk-extensions`, the `install.sh` path)
  plus the comment in `packaging/flatpak/jterm.sh`.
- Snap: `openjdk-25-jre` (noble-updates has 25.0.5, checked 2026-11-24), and `jterm-launch.sh`'s
  glob `java-25-openjdk-*`.
- **Native access.** JDK 25 warns on restricted methods (seen: FlatLaf's `NativeLibrary` calling
  `System.load`; JNA and pty4j will too). Enable it for the unnamed module rather than silencing
  per library:
  - The jar manifest gets `Enable-Native-Access: ALL-UNNAMED`. It covers every `-jar` launch (fat
    jar, Flatpak, Snap).
  - jpackage launchers run in classpath mode and ignore the manifest, like `Add-Opens` today, so
    MSI/DMG/RPM/DEB pass `--java-options "--enable-native-access=ALL-UNNAMED"`.
- **Audit the warnings JDK 25 prints** with every feature in use (SSH, SFTP, RDP, smart cards,
  printing). Two to watch for: `sun.misc.Unsafe` memory-access warnings (JEP 498, a warning by
  default since JDK 24), and the reflective handles that pin JediTerm 3.70, which are unaffected
  because they are on the classpath. Fix or document each warning; none may reach a user's
  terminal (S4).

### 2. The training switch

Setting the system property `jterm.aotTraining=true` makes jterm leave once startup is complete:
1. Once `show()` has finished and the first local terminal's process has started, wait until the
   EDT is idle (`invokeLater` after the pane's first output, or a short settle delay).
2. Run `MainWindow.shutdown()`, the path File → Quit takes, without the quit question.
3. Exit with status 0.

If no terminal has started after 60 s, exit with a non-zero status, so CI fails instead of hanging
or recording a broken cache.

Rules:
- The switch can only cause an orderly exit. It takes no value other than `true`, names no file
  and changes nothing that is saved. It is read once, in `app.Main`, and handed to `MainWindow`, so
  nothing else in the app can see it.
- Training always runs with a throwaway configuration (`user.home`, `APPDATA`, `LOCALAPPDATA` and
  `XDG_CONFIG_HOME` pointed at an empty temporary folder). So the vault is never opened, no session
  or tunnel starts, `sessions.json` gets the same migrations a first run gets, and nothing from a
  developer's or runner's own config can end up in the cache.
- The update check can't fire during training: its first attempt waits 30–180 s.
- **Why not close from outside:** on Windows, jpackage's `jterm.exe` starts the JVM as a **child
  process**. A close request (`taskkill` without `/F`) sent to the launcher leaves the JVM
  running, and the launcher shows an error box: "GetMessage() failed. System error [1400]". Sent to
  the child, the JVM did not exit cleanly either, and `-XX:AOTMode=create` then refused the recorded
  configuration ("Must be a valid AOT configuration"). Both happened in the 2026-11-24 spike. An
  exit from inside the app is the same on every OS and needs no window tooling.

### 3. Building the cache: one pipeline per installer

The cache is only valid for the exact runtime and classpath it was recorded with. The JVM checks
the JDK build, the classpath and each jar's size and modification time. So **training runs against
the finished app layout, through its own launcher**, as late as possible:

1. Build the app image (`jpackage --type app-image`, or the Flatpak/Snap equivalent).
2. **Record:** start the app's own launcher with
   `JAVA_TOOL_OPTIONS="-XX:AOTMode=record -XX:AOTConfiguration=<tmp>/jterm.aotconf"`, the training
   switch and the throwaway config. `JAVA_TOOL_OPTIONS` reaches the launcher's child JVM (seen in
   the spike: "Picked up JAVA_TOOL_OPTIONS"). The one-step `-XX:AOTCacheOutput` can't be used: it
   starts `bin/java` to build the cache, and jpackage runtimes have no `bin/java`.
3. **Create:** run the same launcher with
   `-XX:AOTMode=create -XX:AOTConfiguration=… -XX:AOTCache=<app dir>/jterm.aot`. Create mode builds
   the cache and exits without running `main`, so it needs no display.
4. Add `-XX:AOTCache=$APPDIR/jterm.aot` to the launcher's options: one line appended to
   `app/jterm.cfg` for jpackage, the launcher script for Flatpak/Snap. It is added only now so that
   steps 2–3 don't run against a cache that doesn't exist yet.
5. **Verify:** start the launcher once more with `-XX:AOTMode=on` (the JVM refuses to start if the
   cache can't be used) and the training switch. A non-zero exit fails the job. This catches a
   cache that is stale, mismatched or broken by a later packaging step, which otherwise falls back
   silently.
6. Build the installer from the app image (`jpackage --type msi|dmg|rpm|deb --app-image …`).

One shared script (`.github/build-aot-cache.sh`, plus a `.ps1` twin for Windows) runs steps 2–5
from the launcher path, so every job runs the same steps.

| Package | Where training runs | Notes |
|---|---|---|
| MSI | `windows-latest` | The runner must give AWT a desktop session (S1). MSI installs keep build timestamps (checked: installed 2.0.0's jar and `modules` still dated 18 Nov, the build day), so the jar's modification time still matches. |
| DMG | macOS runners, each architecture | The cache goes inside `jterm.app` **before** the existing Info.plist edit and ad-hoc re-sign, so the signature covers it. One cache per architecture. Apple Silicon is still untested by hand, but the verify step runs on its runner. |
| RPM el9/el10, DEB | Rocky / Ubuntu containers | Under Xvfb (`xorg-x11-server-Xvfb` / `xvfb`, build-time packages only). The RPM's own spec and desktop-file relocation keep working with `--app-image`. RPM and DEB keep file times. |
| Flatpak | Inside `flatpak-builder` | Needs an X display in the build sandbox (Xvfb in the job container, `build-args: --socket=x11` and `DISPLAY`) (S2). **ostree sets every file time to 0 at commit**, so the jar and `/app/jre/lib/modules` get `touch -d @0` before training. Otherwise the jar's time differs after install and the cache is dropped silently. The verify step must run on the *installed* Flatpak in CI. |
| Snap | `override-build` of the jterm part | Under `xvfb-run`. Snap keeps file times. `enable-patchelf` rewrites the JRE's libraries: check that the cache still matches afterwards (S3). The verify step runs on the built snap. |
| Fat jar (`target/jterm.jar`) | none | Runs on any JDK 25 without a cache. |

### 3a. The MSI and the jar's timestamp (D6)

Found while testing the MSI locally: **an MSI cabinet keeps file times as local time at 2-second
resolution.** WiX writes the build machine's local time (UTC on the runner), and Windows Installer
reads it back as the installing machine's local time. The installed 2.0.0's jar says 19:24:44Z while
its Release run started at 20:14Z: off by the VM's +1 h, and daylight saving time moves it again.
JDK 25 compares the jar's `st_mtime` exactly (`AOTClassLocation::check`; only the runtime's
`modules` file is exempt), so the cache would be dropped on every machine outside UTC. Restoring the
jar's time after install was tested on the VM and is enough.

D6: **the MSI restores it, through a custom action**, at the layer that breaks it:
- `packaging/windows/main.wxs` is jpackage's JDK 25 template plus two marked blocks (re-sync it on a
  JDK bump, like `packaging/rpm/jterm.spec`). `overrides.wxi` can only set preprocessor variables
  (it is included outside `<Product>`), so the template itself has to be overridden.
- `packaging/windows/msi-ca/jterm_msi_ca.c` (about 100 lines, `build.cmd`, the helper's exploit
  mitigations checked by `check-hardening.py`) exports `RestoreJarTime`. It is deferred,
  impersonated (the user's own rights), after `InstallFiles`, on install, repair and upgrade.
  `CustomActionData` is `<INSTALLDIR>app\jterm.jar|<FILETIME>`. It only sets the last-write time
  of that one file (`FILE_WRITE_ATTRIBUTES`, reparse points not followed) and never fails the
  installation (`Return="ignore"`): a jar it can't touch costs speed only. No script engine and no
  extra process, which a managed laptop's endpoint protection might flag.
- `release.yml` writes `overrides.wxi` after the cache step: the DLL's path and the jar's
  `LastWriteTimeUtc` as a FILETIME.
- Windows Installer treats an unversioned file whose modified time differs from its created time as
  changed by the user, so a *repair* leaves the jar in place (which is what we want). Upgrades remove
  the old product first (`RemoveExistingProducts` before `CostInitialize` in the template), so they
  always install the new jar.
- CI installs the MSI after moving the runner to "W. Europe Standard Time", so the shift is actually
  exercised, and verifies the installed copy with `-XX:AOTMode=on`.

Alternatives rejected: jterm correcting its own jar at startup (the first launch after every
install or upgrade would miss the cache, and the app would write into its install folder); linking
jterm and its libraries into the runtime as one module, where nothing is time-checked (large, risky,
touches every package).

### 3b. Every package format, and how the jar keeps its time

Found while testing the Linux packages: **jpackage copies an app image without its file times**
when it builds an RPM, DEB or DMG from it (installed jar 13:33:25, trained image 13:33:12). RPM,
DEB, DMG and squashfs all store exact times, so each format gets the trained jar's time back at
build time, and CI installs every package and verifies the installed copy with `-XX:AOTMode=on`:

| Package | Recorded where | Jar time restored by |
|---|---|---|
| MSI | the Windows app image, `windows-latest` | the MSI custom action at install (section 3a) |
| RPM el9/el10, DEB | **one** Linux app image, recorded once in `build-linux-image` (Xvfb on `ubuntu-latest`) and handed over as a tar (an artifact zip would lose the time) | RPM: `touch` in `packaging/rpm/jterm.spec`'s `%install` (`JTERM_JAR_MTIME`, filled in by CI). DEB: `.github/deb-restore-jar-time.sh` repacks the finished `.deb` (jpackage has no hook before `dpkg-deb`) |
| DMG | each architecture's `.app`, before the ad-hoc re-sign | `.github/dmg-restore-jar-time.sh` (read-write convert, `touch`, convert back; signatures seal contents, not times) |
| Flatpak | inside `flatpak-builder`, jterm module (`--socket=x11` build arg, Xvfb) | the jar is set to time 0 before recording, which is what ostree stores |
| Snap | through the installed snap (its patched JRE only runs from `/snap`), `--record-only` | nothing needed: the cache is added with `unsquashfs` + `snap pack`, which keep the time |

One Linux image for three packages works because the cache belongs to the jar and the jlinked
Temurin runtime, the same on every distribution; each job adds its own RDP helper under
`lib/app/rdp` (no classes). It also avoids recording on Rocky 10, which has no Xvfb (the installed
RPM is checked there under `xwfb-run` with weston from EPEL).

The training rule was loosened for the Flatpak: done once the first terminal **pane** has been open
3 s, alive or not, because `flatpak-spawn --host` has no portal inside a build sandbox.

Tested locally: MSI (Win11 VM, real install under a second account), RPM el9 and el10 and DEB
(Podman, installed and verified), Flatpak (CI image in Podman), DMG (Intel macOS VM), Snap (Ubuntu
26.04 VM).

**A training run must fail unless it completes.** On the Mac, started from an SSH session (no
desktop), `new JFrame()` threw `HeadlessException`; AWT then shut down by itself and the JVM exited
0, so a broken start was recorded (a 25 MB cache instead of 46) and "verified". Now a training run
starts a non-daemon watchdog in `Main` (exit 3 after 120 s unless `MainWindow` exits 0 first), and a
startup that throws exits 3 at once.

### 4. When the cache doesn't match

The default `-XX:AOTMode=auto` starts without the cache when it can't be used (seen in the spike: an
app image whose `-XX:AOTCache` file was missing started normally). So a mismatch costs speed, never
a start. Measured with a touched jar: `auto` prints a warning plus two `[error][aot]` lines ("shared
class paths mismatch") and starts; `on` prints the same and exits 1. The verify step (pipeline step 5)
is what stops a release from shipping a cache that is never used. Before the build is called done, check what a mismatching cache prints on stderr: a
jpackage launcher has no console on Windows, but the Flatpak and Snap launchers inherit the
terminal's.

### 5. Security

- **The cache is code-equivalent input** (class metadata the JVM maps instead of parsing jars). It
  lives in the install folder, built in CI from the shipped jar, with the same owner and
  permissions as the jar: root-owned for RPM/DEB/DMG, read-only image for Flatpak/Snap, the
  per-user install folder for the MSI. That folder is as writable as `jterm.jar` itself, so nothing
  new can be written there.
- **Never a cache created at run time in a user-writable folder** (`-XX:+AutoCreateSharedArchive`
  or `AOTCacheOutput` under the config or cache folder). On root-owned installs that would add a
  user-writable input to the process that holds the unlocked vault and hands the helper its
  passwords. It's the same rule `RdpHelperLocator` follows ("never `PATH` or the jar's directory").
- `JAVA_TOOL_OPTIONS` could inject a cache today, as it can inject any agent. That is not new and
  not jterm's to fix.
- Training uses an empty configuration (section 2), so the cache can hold no session, host name,
  key path or vault data. The archived heap holds JDK objects, such as interned strings and class
  mirrors, not jterm's state. Spot-check a built cache with `strings` for the training folder's path
  and anything that looks like user data.
- Installer size grows by the cache, ~49 MB uncompressed on Windows. Measure the compressed size
  per package.

### 6. Documentation

- A CLAUDE.md section "Startup runs from an AOT cache", covering: the pipeline, the training
  switch, D4, "a later packaging step must not touch the jar or runtime after training", the
  Flatpak mtime rule, and the verify step.
- A JDK bump becomes a two-place change (`setup-java` and the Flatpak/Snap JDK package), like the
  FreeRDP and runtime bumps already listed there.

## Spikes before building

- **S1:** `windows-latest` can show a Swing window and run training. A one-job workflow that
  launches the app image with the switch and `-XX:AOTMode=record`.
- **S2:** Flatpak: a display inside the `flatpak-builder` sandbox, and the `touch -d @0` rule
  (install the built Flatpak, run the verify step).
- **S3:** Snap: the cache still matches after `enable-patchelf` and after the snap is installed.
- **S4:** JDK 25 warnings audit (section 1) across SSH, SFTP, RDP (sound, smart cards, printing),
  Flatpak and Snap.
- **S5:** Cold start on Windows, the user's actual complaint: first launch after installing a
  locally built MSI and after a reboot, with and without the cache. If Defender scanning
  dominates, the cache helps warm starts only, and that should be stated plainly.
- **S6:** The real gain through a jpackage launcher. The 900 ms was measured with a full JDK 25;
  the jpackage measurement failed for the reason given in section 2 and needs the training switch.

## Testing

- Unit-test the training switch's decision logic (Swing-free: "terminal started → exit 0", "60 s
  without → non-zero"), like `QuitSummary`.
- CI: the verify step in every packaging job.
- Measure on the Win11 VM with `C:\Users\user\bench\bench.ps1`: installed MSI with and without the
  cache, 5 warm launches plus the first launch after install and after a reboot.
- Live: the user's work laptop, the original complaint.
- Regression: one run of every packaged build with the jterm features listed in S4, because a JDK
  bump touches more than startup.
