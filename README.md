<p align="center">
  <img src="docs/readme/hero.webp" width="100%" alt="A dark phone showing a list of cards with amber, green and blue status dots, with a herd of sheep and goats drawn in terminal characters flowing toward it">
</p>

<h1 align="center">OpenHerdr</h1>

<p align="center"><strong>Your herdr agents, in your pocket.</strong><br>
A native Android companion for <a href="https://herdr.dev">herdr</a>: see which agents need you, read their
conversations and answer them from your phone, over plain SSH.</p>

<p align="center">
  <a href="https://github.com/enzodevs/openherdr/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/enzodevs/openherdr/ci.yml?branch=main&style=flat-square&label=CI" alt="CI status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-2f3640?style=flat-square" alt="Apache-2.0 license"></a>
  <a href="app/build.gradle.kts"><img src="https://img.shields.io/badge/Android-10%2B%20(API%2029)-3b3d42?style=flat-square&logo=android&logoColor=white" alt="Android 10 or newer"></a>
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-4b4e55?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose">
  <img src="https://img.shields.io/badge/no%20cloud-no%20telemetry-1f6f4a?style=flat-square" alt="No cloud, no telemetry">
</p>

<p align="center">
  <a href="#-quick-start">Quick start</a> ·
  <a href="#-features">Features</a> ·
  <a href="#-herdr-desktop">Herdr desktop</a> ·
  <a href="#-security-model">Security</a> ·
  <a href="#-setup">Setup</a> ·
  <a href="#-build">Build</a> ·
  <a href="#-integration-tests">Tests</a>
</p>

---

Coding agents stop to ask questions. When you step away from the desk, one is often waiting on a
`y/n` while another finished ten minutes ago. **OpenHerdr** puts herdr's workspaces on your phone, so
you can see the waiting agent, read what it did and answer it. Nothing extra runs on the server: the app
talks to herdr's own socket through SSH.

- 🚦 **Live status, at a glance.** Every agent grouped by workspace and tab: needs you, working, done, idle.
- 💬 **Real chat view.** Claude Code, Codex and Pi conversations read from the agent's own session file,
  with Markdown and tool calls. The terminal is one tap away.
- ✋ **Answer in one tap.** The waiting prompt is shown inline, next to `y`, `n`, `Enter` and number keys.
- 🖥 **Terminal and Desktop together.** The herdr TUI and Herdr desktop (herdr-core) on the same machine
  appear in one merged list.
- 🎙️ **On-device dictation.** NVIDIA Parakeet runs on the phone. Audio never leaves it.
- 🔐 **No bridge, no cloud.** Your SSH key lives in the Android Keystore, the server's host key is pinned,
  and there are no accounts, telemetry or push services.

<p align="center">
  <img src="docs/readme/chat.gif" width="100%" alt="Demo: the dashboard shows Claude needs you; its chat shows the pending edit prompt, Enter approves it, Claude finishes and a notification appears; then a new task is typed to Pi, which works and replies that the test passed">
</p>

> OpenHerdr is an independent community project. It is not affiliated with or endorsed by the herdr project.

## ⚡ Quick start

1. **Install** the APK from [Releases](https://github.com/enzodevs/openherdr/releases) (check it against the
   published `.sha256`), or [build it](#-build). Herdr desktop support is on `main` and not in a release yet.
2. **Share the device key.** In the app, open **Device key** and send the public key to yourself.
3. **Authorize it** on the server in `~/.ssh/authorized_keys`, restricted to what the app needs:

   ```
   restrict,port-forwarding ecdsa-sha2-nistp256 AAAA... openherdr@phone
   ```

4. **Add the server** (host, port, user, optional herdr session), connect, and compare the host key
   fingerprint with `ssh-keygen -lf /etc/ssh/ssh_host_<type>_key.pub` before trusting it.

The server needs `sshd` with public key login and herdr running. Stream local forwarding is on by default
in OpenSSH. More detail in [Setup](#-setup).

## ✨ Features

- Dashboard of every herdr agent grouped by workspace and tab, with live status (needs you / working / done / idle)
- **Chat view** of Claude Code, Codex and Pi conversations (messages, Markdown, tool calls with their output),
  read from the agent's own session file over SFTP. The colored terminal is one tap away.
- One-tap answers (`y`, `n`, `Enter`, `1`–`3`, arrows, `Esc`, `Ctrl+C`), with the waiting prompt shown inline
- Plain terminals are first-class: open them in the same terminal view and run commands
- Create workspaces, tabs and panes, optionally starting `claude` or `pi`. New panes open in the background so
  the PC keeps its focus. Closing always lists what will end first.
- Attach photos, screenshots or files to a prompt. They are uploaded over SFTP to a private directory on the server.
- **On-device dictation** with NVIDIA Parakeet TDT 0.6B v3 (25 European languages, Portuguese included) via
  sherpa-onnx. A take survives the app being killed and is only deleted once its text was delivered.
- Notifications when an agent blocks on you or finishes, generated on the phone from the live connection
- Several servers (for example LAN and WireGuard addresses of the same machine) and named herdr sessions

Works with any agent herdr understands: Claude Code, Codex, Pi, OpenCode, Copilot CLI and more. For the most
accurate status, install herdr's integrations on the server, e.g. `herdr integration install claude`.

## 🖥 Herdr desktop

When the same machine also runs Herdr desktop (`herdr-app`, built on herdr-core), OpenHerdr finds its socket
and lists its spaces next to the TUI's workspaces, each marked **Terminal** or **Desktop**. Both stay live
over one SSH connection, and each reconnects on its own.

<p align="center">
  <img src="docs/readme/desktop.gif" width="100%" alt="Demo: the merged list shows a Terminal workspace and a Desktop space; New workspace offers Terminal or Desktop, Desktop is picked with a directory, and the new shell opens in the terminal view where ls lists guide.md">
</p>

- **Auto-detected.** The app probes the core socket at `/run/user/<uid>/herdr-core/default.sock`, then
  `~/.local/state/herdr-core/default/default.sock`. For custom XDG directories, named sessions or a configured
  endpoint, set the absolute path under **Advanced → Herdr desktop socket**. No remote config is read and no
  shell command runs.
- **Create on Terminal or Desktop.** New workspaces ask where to open. Herdr desktop names a new space after its
  folder and adopts the terminal while its window is open. Until then the terminal is listed under
  **Unplaced terminals**. A create whose reply was lost is checked by request ID before you can retry it.
- **Answer and type.** Desktop terminals show status and attention, accept commands and keys, and take
  attachments.

**Current limits**

- Desktop terminals open in the **terminal view, not chat**: herdr-core does not report the agent session that
  the chat needs. The terminal view is plain text, without color.
- **No rename or close of desktop spaces or tabs** from the phone, and no directional splits. Do those on the
  desktop. Single desktop terminals can be ended, after a confirmation.

The wire mapping, discovery order and captured socket exchanges are in
[docs/herdr-core-protocol.md](docs/herdr-core-protocol.md).

## 🔐 Security model

- **Nothing runs on your server.** OpenHerdr opens SSH `direct-streamlocal` channels straight to herdr's own
  sockets (`~/.config/herdr/herdr.sock`, and herdr-core's socket when present). No bridge binary, no install
  script, no extra daemon, no open ports, no remote shell commands.
- **Your key never leaves the phone.** The SSH key is a P-256 key generated inside the Android Keystore
  (StrongBox when available). The app can ask it to sign; nobody can copy it out.
- **Explicit server trust.** The first connection shows the server's host key fingerprint and waits for you to
  confirm it. A different key later is refused, not silently accepted.
- **No cloud.** No accounts, no telemetry, no push service, no over-the-air code updates. Notifications are
  generated on the device from the live SSH connection.
- **Confirmed destructive actions.** Closing a pane, tab or workspace first shows exactly what will end.

## 🛠 Setup

1. On the server: `sshd` with public key login (stream local forwarding is on by default in OpenSSH) and herdr running.
2. In the app: open **Device key** (lock icon) and share the public key.
3. On the server, add it to `~/.ssh/authorized_keys`. It only needs socket forwarding, so you can restrict it:

   ```
   restrict,port-forwarding ecdsa-sha2-nistp256 AAAA... openherdr@phone
   ```

4. Add the server in the app (host, port, user, optional herdr session) and connect.
5. Compare the fingerprint the app shows with `ssh-keygen -lf /etc/ssh/ssh_host_<type>_key.pub` on the server, then trust it.

Away from home, reach the server through a VPN such as WireGuard or Tailscale rather than exposing SSH to the internet.

On Samsung and other aggressive battery managers, add OpenHerdr to the apps that never sleep so notifications
keep arriving.

## 🏗 Build

Requirements: JDK 17, Android SDK with platform 37.2.

```sh
export JAVA_HOME=/path/to/jdk-17
scripts/fetch-sherpa.sh             # speech runtime AAR, checksum-verified
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest    # unit tests
```

Build release, not debug: debug builds stutter in Compose. The speech model is not bundled; see
[AGENTS.md](AGENTS.md) for where to put it.

## 🧪 Integration tests

They run against a real `sshd`, a named herdr TUI session and an isolated herdr-core, all private to the run:

```sh
JAVA_HOME=/path/to/jdk-17 scripts/run-it.sh --isolated            # add --desktop to include herdr-app
```

The harness never sends input to your default herdr server. Details are in [AGENTS.md](AGENTS.md).

The demos above are real phone recordings against a throwaway herdr session, framed with
[HyperFrames](https://www.npmjs.com/package/hyperframes) by [`docs/readme/demo.py`](docs/readme/demo.py).

## 📄 License

[Apache License 2.0](LICENSE). Bundled fonts: Unbounded and Geist (SIL OFL 1.1, see `licenses/`). Uses
sherpa-onnx (Apache-2.0), Kyant Backdrop (Apache-2.0), multiplatform-markdown-renderer (Apache-2.0), JSch (BSD).
The Parakeet model is NVIDIA's, under CC-BY-4.0.
