
<h1 align="center">Gatta Core</h1>

<p align="center"><a href="README.md">简体中文</a> | <strong>English</strong></p>

<p align="center"><strong>System-level AI assistant for Android, built on Eta · Now with PC Control</strong></p>

<p align="center"><a href="https://github.com/quw11113-star/GattaCore/stargazers"><img src="https://img.shields.io/github/stars/quw11113-star/GattaCore?logo=github&amp;label=Stars&amp;color=1677FF" alt="GitHub Stars"></a> <a href="https://github.com/quw11113-star/GattaCore/releases"><img src="https://img.shields.io/github/downloads/quw11113-star/GattaCore/total?logo=github&amp;label=Downloads&amp;color=1677FF" alt="Total GitHub Releases downloads"></a> <img src="https://img.shields.io/badge/minSdk-33-3DDC84?logo=android&amp;logoColor=white" alt="minSdk 33"></p>

Gatta Core is a system-level AI assistant for Android built on [Eta](https://github.com/Mangi-11/Eta). Building on Eta's capabilities, it adds **PC Control (PC Agent v1.06)**: the AI on your phone can connect directly to your Windows PC to run commands, search and edit large codebases, use interactive ConPTY terminals, manage windows, capture screenshots, and send keyboard/mouse input.

## New: PC Control (PC Agent v1.06)

### Phone-side tools

After configuring the PC server URL and access token under **Settings → PC Control**, the agent gets 9 tools:

| Category | Tool | Description |
| --- | --- | --- |
| Core | `pc_ping` | Checks whether the PC agent is online and returns hostname, OS, and working directory |
| Core | `pc_act` | Dispatches structured actions (commands, background jobs, ConPTY, Git, desktop control, etc.) |
| Core | `pc_file` | Reads or writes text files on the PC |
| Coding | `pc_glob` | Recursively finds files by glob (ripgrep-first, respects `.gitignore`, sorted by mtime desc) |
| Coding | `pc_grep` | Searches text or regex across the codebase (`content` / `files_with_matches` / `count`) |
| Coding | `pc_read` | Reads files in slices, batches multiple reads, or extracts symbol outlines (`outline`) |
| Coding | `pc_edit` | Performs atomic multi-location text edits with revision checks |
| Coding | `pc_patch` | Applies multi-file Codex / Unified Diff patches with automatic rollback on failure |
| Coding | `pc_exec` | Runs sync/background commands with structured `verify` error diagnostics |

Supported `pc_act` actions:

- **Commands & background jobs:** `exec` (sync PowerShell / cmd), `exec_bg` (long-running background job), `bg_status`, `bg_wait` (incremental byte-offset wait), `log`, `kill`
- **Interactive terminal (ConPTY):** `pty_start`, `pty_write`, `pty_read`, `pty_resize`, `pty_list`, `pty_kill`
- **Codebase & Git:** `ls`, `glob`, `read_text`, `read_many`, `write_text`, `edit_text`, `apply_patch`, `grep`, `outline`, `verify`, `git`
- **Scripts, system & desktop:** `run_python`, `which`, `window` (list / focus / minimize / maximize / close), `clipboard` (get / set), `shot` (DPI-aware screenshot), `keys`, `mouse`, `volume`, `say`

The PC service supports `allowed_roots` workspace isolation and redacted audit logging across endpoints. Address, token, and per-request timeout are visible and editable in Settings.

### PC-side service

Download the Windows installer directly from [`pc-agent/GattaCore-PCAgent-Setup.exe`](pc-agent/GattaCore-PCAgent-Setup.exe) (checksum in [`pc-agent/SHA256SUMS`](pc-agent/SHA256SUMS)) and run it:

- **Self-contained runtime (no Python required):** extracts service files, generates an access token and launcher script, and helps allow TCP port `8765` through Windows Firewall
- **Fresh install & in-place upgrade:** detects an existing installation, stops old processes, replaces runtime files, and preserves your token, port, and working directories so your phone stays paired; also supports silent upgrade (`--upgrade --dir "<path>"`)
- Listens on port `8765` by default with bearer-token authentication; enter `http://<PC-IP>:8765` and the displayed token under **Settings → PC Control** on your phone

See [`app/src/main/assets/pc-agent/README.txt`](app/src/main/assets/pc-agent/README.txt) for full details and PC agent source files.

## Why Gatta Core

Too cold in winter to get out of bed.

Scrolling on the phone under the blanket while the PC sits idle on the desk—getting it to do anything meant climbing out to sit in front of it. Since the agent on the phone can already handle mobile tasks, wiring the PC into the same toolbox was only one step away.

In practice it boils down to one thing: say a sentence from bed, and the AI runs commands, edits files, and launches programs on the PC.

## Quick Start

1. Download the APK from [Releases](https://github.com/quw11113-star/GattaCore/releases) and install it (Android 13+, ARM64)
2. Add your API key under **Model Providers**, or sign in with a Codex / Grok subscription
3. To enable PC Control: download and run the [Windows installer](pc-agent/GattaCore-PCAgent-Setup.exe), then enter the URL and token under **Settings → PC Control** and enable the toggle

## Other Capabilities

Aside from the additions above, Gatta Core shares its system-level assistant capabilities, permission and data boundaries, model/BYOK support, and UI with the Eta-based foundation. See the [Eta README](https://github.com/Mangi-11/Eta) for the full overview.

## Documentation

These technical docs are currently written in Chinese:

- [Build Guide](BUILD_GUIDE.md): building the APK and Windows PC Agent EXE from source
- [Releasing Guide](.github/RELEASING.md): `publish-release.yml` and `android-release.yml` release workflows
- [Agent Runtime](docs/AGENT_RUNTIME.md): agent loop, provider protocols, tool registry, steering, and recovery
- [Technical Implementation](docs/TECHNICAL.md): system tools, data retrieval, browser, terminal, and system integrations
- [Device Support & Permissions](docs/ROOTLESS_SUPPORT.md): unrooted vs. rooted devices, workspace, and background execution
- [HyperOS System Entry Points](docs/HYPEROS_SYSTEM_ENTRY.md): power-button and Circle to Search integration
- [Native Terminal Components](docs/TERMINAL_NATIVE.md): PTY and PRoot components and rebuilding bundled source
- [Voice Recognition & TTS](docs/VOICE.md) · [Optional Characters](docs/CHARACTERS.md)

## License

Gatta Core is distributed under the [GNU General Public License v3.0](LICENSE), consistent with upstream [Eta](https://github.com/Mangi-11/Eta). Original author copyright notice is retained: Copyright © 2026 蛮吉 (Mangi-11). This software is provided "as is", without any express or implied warranty.
