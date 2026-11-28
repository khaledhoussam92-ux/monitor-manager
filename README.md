# Open Source Android System Monitor & Task Manager

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-10%2B-green.svg)](https://developer.android.com/about/versions/10)
[![Version](https://img.shields.io/badge/Version-3.0-blue.svg)](https://github.com/khaledhoussam92-ux/monitor-manager/releases/tag/v3.0)
[![Backend](https://img.shields.io/badge/Backend-Root%20%7C%20Shizuku-orange.svg)](#system-access-root-or-shizuku)
[![Privacy](https://img.shields.io/badge/Internet-Not%20required-lightgrey.svg)](#privacy)

A tiny, fast, open-source Android system monitor that shows every running
process, per-app CPU and RAM, and live CPU, GPU, memory and thermal
performance — running with **Root** or **Shizuku**, your choice.

No accounts, no analytics, no ads, no internet. All system data is read
and shown on this device only.

> **Download the app:** get `SystemMonitor-3.0.apk` from the
> [**Releases**](https://github.com/khaledhoussam92-ux/monitor-manager/releases/tag/v3.0)
> page — no build required.
>
> - Version: **3.0** (`versionCode 5`) · Package: `com.systemmonitor.root`
> - Size: **~224 KB** · SHA-256:
>   `139482ca42adc4ea8b972a7ab43a2834af79095a1eddaeefe1f489d9c3cf662f`

## Screenshots

| Setup | Processes |
| :---: | :---: |
| ![Setup](docs/screenshots/setup.jpg) | ![Processes](docs/screenshots/processes.jpg) |
| **Performance** | **Settings** |
| ![Performance](docs/screenshots/performance.jpg) | ![Settings](docs/screenshots/settings.jpg) |

Screenshots taken on a Motorola Edge 40 Neo (MediaTek MT6879V, 8 cores,
11.2 GB RAM).

## Features

### Processes

- **Grouped by app** — every running app with its total CPU % and RAM,
  expandable to see each of its processes.
- **Sortable columns** — sort by Memory, CPU, GPU or Network.
- **Search** — find any app or PID instantly.
- **Filters** — Apps / System / All.
- **Live totals** — app count, process count and total RAM at a glance.

### All processes & safety

- A second view lists **every raw process** with PID, UID, CPU, RAM,
  state, a System/User badge and a safety classification:
  - 🟢 **Safe** — cached user-app process, safe to stop.
  - 🟡 **Caution** — stoppable, but the app may restart or lose
    background work.
  - ⚪ **Protected** — system, foreground, launcher or this app itself.
    Protected processes are never offered a stop button.
- **Stop safe processes** — one tap stops all Safe processes and reports
  exactly how much RAM was freed.

### Per-process actions

- **Kill** (`kill -9`, verified against the process start time so the
  right process is stopped).
- **Force-stop** (`am force-stop`).
- **App info** and a **details dialog**: package, version, install time,
  UID, foreground time, battery usage estimate and GPU memory.

### Clean

- **One-tap Clean** force-stops background user apps. Foreground apps,
  the launcher, the input method and SystemMonitor itself are always
  skipped.

### Performance

- **Live CPU graph** with per-core bars and frequencies, plus a
  per-core graph view.
- **GPU** usage and GPU memory.
- **Memory**: RAM, Swap (ZRAM), GPU memory share.
- **Storage, Network** (throughput, received/sent) and **Battery**
  (charge level).
- **Temperatures** with a full thermal-zones list.
- **Device facts**: chip, device model, max speed, logical cores,
  clusters, uptime, process and thread counts.

### System access: Root or Shizuku

- **Dual backend** — run everything through **Root** (`su`) or through
  **Shizuku** (shell UID). Pick either one in the Setup tab.
- **Shizuku UserService** (`IShellService`) or a persistent `su` shell —
  the same batched shell commands on both backends.
- **Graceful fallback** — if the selected backend is unavailable, the
  app shows limited data instead of an empty screen.

### Setup checklist

- Backend status (Root / Shizuku, live).
- Usage access.
- Battery optimization exemption (so sampling is not throttled while
  the app is open).
- **Wireless debugging toggle** (via Root) with an **Auto-off** option
  that turns wireless debugging off automatically for security.
- Per-app network stats, granted through the selected backend.

### Settings

- **Refresh speed**: High (1s) / Normal (2s) / Low (5s) / Pause.
  Faster sampling means smoother graphs and slightly more CPU and
  battery use.
- **Export process list** and **Copy process list** (share as text).
- Light / dark themes and a wide-screen layout for tablets and
  landscape.

## Quick start

1. Download `SystemMonitor-3.0.apk` from the
   [Releases](https://github.com/khaledhoussam92-ux/monitor-manager/releases/tag/v3.0)
   page and install it.
2. Open the **Setup** tab and choose **Root** or **Shizuku**.
3. Grant the permission when asked.
4. **Restart the app after granting Root or Shizuku permission** so the
   new backend takes effect.
5. Tap **Continue** — everything should now read as ready.

> **After a reboot:** Shizuku must be started again (open the Shizuku
> app and tap Start — SystemMonitor reconnects automatically), unless it
> runs as root. Root grants persist across reboots in
> Magisk / KernelSU / APatch — if your manager asks again after a
> restart, allow SystemMonitor once more.

## Requirements

- Android 10 (API 29) or newer.
- One of:
  - **Root** (Magisk, KernelSU, APatch or similar), or
  - **Shizuku** installed and running
    ([github.com/RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku/releases)).

Without either, the app still opens in a limited-data mode: basic CPU,
memory and network data, plus its own processes.

## Permissions

| Permission | Used for |
| --- | --- |
| `QUERY_ALL_PACKAGES` | Listing installed apps and their processes |
| `PACKAGE_USAGE_STATS` | Foreground time and usage statistics |
| `ACCESS_NETWORK_STATE` | Network throughput |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Battery optimization exemption |
| `moe.shizuku.manager.permission.API_V23` | Shizuku API access |

## Safety

- Killing or force-stopping processes can make apps lose unsaved work
  or restart. The app classifies every process first (Safe / Caution /
  Protected) and never offers to stop Protected processes.
- Stopping a system process can make the device unstable or restart
  it — the app asks for confirmation before any risky action.
- SystemMonitor only acts on processes you explicitly choose (or on
  Safe processes via the Clean / Stop-safe buttons). It never stops
  anything in the background on its own.

## Privacy

- **No internet is used.** The app makes no network requests at all.
- **No accounts, no analytics, no ads, no tracking.**
- All data is collected on the device and shown on the device.
- Backups are disabled (`allowBackup="false"`).

## Building from source

Requires JDK 17+ and the Android SDK (platform 35+).

```bash
chmod +x gradlew   # only needed once if you cloned the repo without the executable bit
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

- The release build is minified with R8 and resource shrinking, and
  comes out at around **230 KB**.
- If a keystore exists at `../../keys/housa-debug.keystore` (relative
  to the project root) the release is signed with it; otherwise the
  release APK is unsigned and you can sign it with your own key.
- GitHub Actions ([`.github/workflows/build.yml`](.github/workflows/build.yml))
  runs the unit tests and builds both APKs on every push and pull
  request.

## How it works

All system data is collected with batched shell scripts (`ps`,
`/proc`, `dumpsys`, `sysfs`) executed through the selected backend —
a persistent `su` shell for Root, or a Shizuku UserService for
Shizuku. Actions (kill, force-stop, clean) use the same shell
commands on both backends; the shell UID is sufficient for them.
A few readings (some GPU and thermal nodes) may be unavailable under
Shizuku on some devices and degrade gracefully.

## Project structure

```text
app/src/main/java/com/systemmonitor/root/
├── MainActivity.java   # Tabs, process lists, actions, settings
├── Sampler.java        # Live CPU / memory / GPU / thermal sampling
├── Shell.java          # Root (su) and Shizuku backends
├── ShellService.java   # Shizuku UserService (IShellService.aidl)
├── Cleaner.java        # Clean / stop-safe logic
├── Safety.java         # Safe / Caution / Protected classification
├── PerfPage.java       # Performance tab (graphs, device facts)
├── SetupPage.java      # Setup tab (backend, checklist)
├── AllProcsPage.java   # Raw "all processes" view
├── ProcAdapter.java    # Grouped process list
├── AllProcAdapter.java # Raw process list
├── Apps.java           # Installed-app data
├── Net.java            # Per-app network stats
├── ProcInfo.java       # Process data model
├── Soc.java            # Chip / SoC facts
├── Ui.java             # Shared UI helpers
└── App.java            # Application: prefs, crash handler, auto-off
app/src/test/java/com/systemmonitor/root/
├── ParserTest.java     # Parser unit tests
├── SafetyTest.java     # Safety-classification unit tests
└── BackendTest.java    # Backend unit tests
```

## Forking & attribution

This project is open source under the **MIT License** — you are free
to use, copy, modify, merge, publish, distribute and sell it.

If you **fork this project, modify it, or base your own work on it**,
you must:

1. **Credit the original source** — keep the copyright notice
   (`Copyright (c) 2026 Housa`) and this license in all copies or
   substantial portions of the software.
2. **Link back to this repository** as the original source:
   <https://github.com/khaledhoussam92-ux/monitor-manager>
3. **Do not present this work as your own original creation.**

Keeping the attribution visible is the only condition — everything
else is up to you.

## Contributing

Issues and pull requests are welcome. Please write them in English,
keep changes focused, and run the unit tests before submitting:

```bash
./gradlew testDebugUnitTest
```

## Credits

- Inspired by [SystemMonitor](https://github.com/OverNightCoder/systemmonitor-app)
  by OverNightCoder — this is a clean-room reimplementation, written
  from scratch in plain Java with programmatic Views.
- [Shizuku](https://github.com/RikkaApps/Shizuku) by RikkaApps — the
  privileged-API framework used by the Shizuku backend.

## Changelog

### 3.0

- Dual backend: Root (`su`) or Shizuku — your choice in Setup.
- All-processes view with Safe / Caution / Protected classification
  and Stop-safe.
- Per-process kill, force-stop, details and GPU memory.
- Performance tab: per-core CPU graph, GPU, ZRAM, thermal zones,
  battery and network.
- Wireless debugging toggle with Auto-off.
- Export / copy process list, refresh-speed control, light/dark
  themes, tablet layout.

## License

[MIT](LICENSE) — Copyright (c) 2026 Housa. See [LICENSE](LICENSE)
for the full text.
