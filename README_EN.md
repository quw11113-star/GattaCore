<h1 align="center">Gatta Core</h1>

<p align="center"><a href="README.md">简体中文</a> | <strong>English</strong></p>

<p align="center"><strong>An Android system-level AI assistant built on Eta — with new PC control</strong></p>

<p align="center"><a href="https://github.com/quw11113-star/GattaCore/stargazers"><img src="https://img.shields.io/github/stars/quw11113-star/GattaCore?logo=github&amp;label=Stars&amp;color=1677FF" alt="GitHub Stars"></a> <a href="https://github.com/quw11113-star/GattaCore/releases"><img src="https://img.shields.io/github/downloads/quw11113-star/GattaCore/total?logo=github&amp;label=Downloads&amp;color=1677FF" alt="Total GitHub Releases downloads"></a> <img src="https://img.shields.io/badge/minSdk-33-3DDC84?logo=android&amp;logoColor=white" alt="minSdk 33"></p>

Gatta Core is an Android system-level AI assistant built on [Eta](https://github.com/Mangi-11/Eta). On top of everything Eta can do, it adds **PC control**: the AI on your phone can connect to your Windows computer to run commands, read and write files, manage windows, take screenshots, and drive the keyboard and mouse.

## New: PC control (PC Agent)

### Phone-side tools

Once the PC Agent address and access token are configured in **Settings → PC control**, the AI can call three tools:

| Tool | Purpose |
| --- | --- |
| `pc_ping` | Check the PC service; returns hostname, OS and current directory |
| `pc_act` | Send a structured action to the PC |
| `pc_file` | Read or write a text file on the PC |

Actions supported by `pc_act`:

- **Commands**: `exec` (PowerShell / cmd), `exec_bg` (background long-running jobs), `bg_status`, `bg_wait`, `log`, `kill`
- **Files**: `ls`, `read_text`, `write_text`, `edit_text`, `grep`
- **Scripts**: `run_python`, `which`
- **Desktop**: `window` (list / focus / minimize / maximize / close), `clipboard`, `shot` (screenshot), `keys`, `mouse`

The address, token and per-request timeout live in Settings, visible and editable; asynchronous handling and status read-back for command actions are managed by the tool layer.

### PC-side service

Download the installer directly from the repository: [`pc-agent/GattaCore-PCAgent-Setup.exe`](pc-agent/GattaCore-PCAgent-Setup.exe) and run the wizard — no need to copy scripts by hand:

- The installer bundles its own runtime (no Python needed): the wizard extracts the service files, generates an access token and a one-click launcher, and can allow TCP port 8765 in Windows Firewall
- The service listens on `8765` and authenticates with an access token; after installing, fill `http://<PC_IP>:8765` and the token shown by the wizard in **Settings → PC control**

(The PC-side source lives in `app/src/main/assets/pc-agent/`.)

## Why Gatta Core

Winter. Not leaving bed.

The computer sits on the desk while you are under the covers. You want it to do something, and you have to get up and go sit in front of it. The agent on the phone already handles phone-side work — wiring the computer into the same toolset is just the next step.

What it comes down to: say a sentence from bed, and the AI runs commands, edits files and launches apps on your PC.

## Getting started

1. Download the APK from [Releases](https://github.com/quw11113-star/GattaCore/releases) (Android 13+, ARM64)
2. Enter an API key under **Model provider**, or sign in with a Codex / Grok subscription
3. For PC control: download and run the [PC-side installer](pc-agent/GattaCore-PCAgent-Setup.exe) from the repo, then fill `http://<PC_IP>:8765` and the token shown by the wizard in **Settings → PC control**

## Everything else

Apart from the additions above, the rest of Gatta Core — system-level assistant capabilities, permissions and data boundaries, models and BYOK, UI previews — is the same as the version built on Eta. See the [Eta README](https://github.com/Mangi-11/Eta).

## License

Gatta Core is distributed under the [GNU General Public License v3.0](LICENSE), consistent with upstream [Eta](https://github.com/Mangi-11/Eta). The original author's copyright notice, Copyright © 2026 蛮吉 (Mangi-11), is retained. This software is provided "as is", without any warranty.
