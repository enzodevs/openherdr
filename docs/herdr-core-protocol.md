# OpenHerdr and the herdr-core socket

OpenHerdr can discover both backends on one SSH session. Use core's plain JSON-RPC for the terminal list, layout, status, snapshots and prompt submission. Two features need different treatment on core 0.1.22. Color requires a framed VT stream. Chat requires an agent session identity that core's public API does not supply.

## Evidence and capture scope

| Command or socket request | Captured output |
|---|---|
| `hc --version` · `herdr-app --version` | `hc 0.1.22` · `herdr-app 0.1.18` |
| `hc schema \| jq -r '.openrpc, .info.version'` | `1.3.2`, `0.1.22`. The first number versions the schema format. Wire generation is `1`. |
| `doc.get {"name":"herdr-app"}` on the existing `/run/user/1000/herdr-core/default.sock` | `{"value":{"spaces":[]},"version":14}` at observation time. `terminal.list {}` returned zero live terminals. |
| `jq 'keys' ~/.local/state/herdr-core/default/docs.json` | `["herdr-app"]` |
| Observer attach on the isolated core, after `hello {"generation":1,"framed":true}` | `terminal.attach {"terminal":"t2","observe":true,"cols":80,"rows":8}` returned channel 1. Its first DATA payload was 331 bytes and contained ESC and the screen text `READY`. |

The fixtures are actual socket lines from an isolated Linux core with `HC_SESSION=fixture`, an explicit scratch `HC_SOCKET`, private XDG runtime/state/config directories and a scratch login home. Each file pairs outgoing requests and incoming replies by ID. Notifications have no ID. The reconnect file includes a separate RPC connection for the document read. A controlled PTY program reported OSC 7501 states and echoed received bytes in hex. The layout value was supplied by the probe using the desktop model. The temporary path and hostname were substituted. Desktop placement was checked against source. [Wire fixtures](../app/src/test/resources/herdr-core/)

Source references below are relative to the supplied `herdr-core/master` and `herdr-app/master` opensrc checkouts. Core Rust filenames are under `crates/herdr-core/src/`. The installed `hc schema` and captured replies define the wire contract where checkout details differ.

## OpenHerdr TUI calls mapped to core

| OpenHerdr TUI call | herdr-core equivalent or gap |
|---|---|
| `ping` (protocol 22) | `hello {generation:1}` returns version, core ID, methods and features. |
| `workspace.list`, `tab.list` | One `doc.get {name:"herdr-app"}` per machine yields spaces, tabs and layout nodes. |
| `pane.list`, `pane.process_info` | `terminal.list {}` for all live records, `{all:true}` for retained finished records too. Join layout leaves by terminal address. `terminal.get {terminal}` returns one record directly. |
| `agent.list` | Project `status`, `foreground`, `turn` and `labels` from the same terminal records. Session identity is a gap. |
| `pane.read` (plain / ANSI) | `terminal.read {terminal,lines}` gives plain text. For color, use `terminal.attach` in framed mode. |
| `pane.send_text` alone | No arbitrary paste-only plain RPC. An interactive framed attach accepts input DATA. |
| `pane.send_text` + Enter | One `terminal.send {terminal,text}`. For Enter alone, use `terminal.keys`. |
| `pane.send_keys` | `terminal.keys {terminal,keys:[...]}`, encoded for the program's keyboard modes. |
| `events.subscribe` | Same method name, different envelope, filters, snapshot and recovery. One unfiltered subscription covers every terminal and document. |
| `workspace.create`, `tab.create`, `pane.split` | `terminal.run` creates the process. Desktop labels enable adoption. Named groups and exact split placement belong to the layout document. |
| `workspace.rename`, `tab.rename`, `pane.rename` | Change the space/tab `name` or pane node `title` in the versioned document. `terminal.label` changes terminal metadata. |
| `pane.close`, `tab.close`, `workspace.close` | `terminal.kill` ends a program. Group closure needs confirmed affected terminals and a layout edit. Core has no atomic group-close RPC. |

TUI call sites are in [HerdrClient.kt](../app/src/main/java/dev/cambraia/openherdr/protocol/HerdrClient.kt). Core method names and parameters come from `hc schema`. Desktop command handlers are in app `src/window.rs`.

## Socket discovery and framing

On Unix, `HC_SESSION` selects the scope (trimmed, default `default`). Core checks `HC_SOCKET`, then `socket` in `$XDG_CONFIG_HOME/herdr-core/config.toml` (default `~/.config`), then resolves the standard path as follows.

1. With `XDG_RUNTIME_DIR` set, `$XDG_RUNTIME_DIR/herdr-core/<session>.sock`.
2. Otherwise, if `/run/user/<uid>` exists, `/run/user/<uid>/herdr-core/<session>.sock`.
3. Otherwise, `$XDG_STATE_HOME/herdr-core/<session>/<session>.sock` (default `~/.local/state`).

Overrides change the client endpoint independently of state. Holder sockets are internal. Core creates private socket/state directories. SSH host-key pinning and the remote account's access to the Unix socket supply the trust boundary. See core `paths.rs::Paths::from_env`, `platform/unix.rs::endpoints`, `docs/security.md`.

**Shell-free discovery.** OpenHerdr uses SFTP home for the TUI socket (`~/.config/herdr/herdr.sock` or `sessions/<name>/herdr.sock` beneath that directory). A core socket path in the server profile is authoritative. Leave it empty to probe `/run/user/<uid>/herdr-core/default.sock` using the SFTP home owner's UID, followed by `~/.local/state/herdr-core/default/default.sock`. A shared or root-owned home can yield a different UID from the login account. Enter the absolute path for custom XDG directories, named sessions or a server-configured endpoint. Discovery reads no remote core configuration. It refreshes candidates after absence or loss and validates each endpoint over SSH streamlocal forwarding. [SSH discovery](../app/src/main/java/dev/cambraia/openherdr/ssh/SshSession.kt)

Plain mode starts immediately. Send one UTF-8 JSON-RPC 2.0 object plus LF per request. Match `id`, then decode `result` or `error.data.kind`. The probe successfully listed terminals before hello. A capability probe using `hello {generation:1}` stays plain. Asking for 22 returned `unsupported_generation`. [Discovery exchange](../app/src/test/resources/herdr-core/discovery.ndjson)

A successful `hello {framed:true}` reply is the **last plain line**. Each subsequent frame has a 9-byte header (little-endian u32 channel, u8 kind, little-endian u32 payload length), then at most 16 MiB of payload. Channel 0 carries JSON-RPC. Attach DATA on its allocated channel starts with a VT repaint, then raw terminal output. Other kinds are CREDIT, CLOSE, RESIZE, FOCUS, FACTS and negotiated AUTOMATIC_INPUT. Streams start with 256 KiB credit. Return CREDIT for consumed bytes. CLOSE detaches the viewer. Use `observe:true` for passive display. Both `cols` and `rows` are required, including for observers. A VT renderer must handle cursor motion and redraws as well as SGR. See `hc schema`, core `schema/README.md`, `wire.rs`, observer capture above.

## Terminals, attention and chat

Use `address` as the terminal identifier (`t1` locally, e.g. `vps/t1` through a registered machine). `name` is an optional launch alias, `title` is the program's current title, and `labels` are string metadata. Desktop can supply a separate pane caption. Startup `argv` and `cwd` are always useful. Prefer `foreground.{name,argv,cwd,pid}` for what is running now when available, including the shell at its prompt. Use `state` for lifecycle. The capture includes a shell with null status and an unplaced terminal with a reporting foreground program. [Terminal exchanges](../app/src/test/resources/herdr-core/terminals.ndjson)

A cooperative program reports OSC 7501. The public root `status` is nullable and contains `state` plus optional facts such as `app`, `kind`, `msg`, `progress` and `title`. `records` can hold additional keyed reports. Desktop resolves program kind from `status.app`, then foreground/startup argv. An executable match can identify a silent agent but cannot establish its state. Keep null status unknown. Desktop derives attention from these fields.

| Report | Display |
|---|---|
| `blocked` or `error` | Needs you |
| `working` | Working |
| Other reported state | Done when `turn > integer(labels["herdr.seen"])`, otherwise idle. Missing/invalid label uses local seen history. |

Core advances `turn` when work ends. Process the turn following a status change. Desktop initializes `herdr.seen="0"` on create and shares a higher seen turn once an agent is actually viewed. OpenHerdr advances the label only after a successful terminal-view read displays the current turn in the opened pane. Chat and background listings leave the label alone. See app `docs/labels.md`, `src/programs.rs::of`, `src/model.rs::status`, `src/window.rs::terminals_listed`. [Status, turn and label events](../app/src/test/resources/herdr-core/events.ndjson)

**Transcript gap.** `hc schema | jq -c '.components.schemas.Status.properties|keys'` returned `["app","kind","msg","progress","state","title"]`. Neither the public Terminal nor Status schema carries TUI's `agent_session`. Terminal `identity` describes the terminal emulator (`"ghostty"` in the capture). Core's private resume data is excluded from the public projection. Claude needs a session ID plus project lookup, Codex needs its UUIDv7 thread ID, and Pi needs its JSONL path. Without an explicitly provided, validated session reference, offer terminal output. Picking the newest file in a shared cwd can open another conversation. See core `terminals.rs::Public`, installed Terminal/Status schemas and [TranscriptLocator](../app/src/main/java/dev/cambraia/openherdr/transcript/Transcripts.kt).

## Desktop layout and lifecycle

Read `doc.get {name:"herdr-app",on?}` for each machine. Its `value.spaces[]` contains `id,name,folder,tabs[]`. Each tab has `id,name,root`. Recurse through `row`, `column` and `stack` children. A `block` with `content.terminal` references a terminal address. Inspect each node's `floating[]` for terminal content too. Preserve nonterminal blocks, hidden children and unknown fields if editing. Machine documents use local IDs. Qualify both layout IDs and terminal addresses when joining forwarded machines. Desktop keeps active space/tab, pane focus and zoom in its private view. Start from the terminal list and keep unreferenced records visible under **Unplaced terminals**. A stale layout can also reference a terminal that has already ended. See app `src/mirror.rs::{Document,View}`, `src/layout.rs::{Kind,Content,Node,Float}`. [Layout exchange](../app/src/test/resources/herdr-core/layout.ndjson)

The outer integer `version` is a compare-and-set revision. The observed desktop value has no schema-version field. A never-written document returns `{value:null,version:0}`. `doc.set {name,value,version}` replaces the entire value, up to 1 MiB. Null deletes the value while preserving revision history. The captured write advanced revision 0 to 1 and a stale write returned `conflict`. An undecodable layout can still coexist with a usable terminal list. See core `api/doc.rs`, app `src/mirror_sync.rs::round_timeout`. [CAS success and conflict](../app/src/test/resources/herdr-core/layout.ndjson)

**Create a space, tab or shell.** OpenHerdr reads the parent space and tab IDs when targeting an existing group. For a new group it generates the desktop's `sp` or `tb` prefix followed by 32 random lowercase hex digits. It sends one `terminal.run` with the destination machine, folder, `keep:true`, and labels `herdr.space`, `herdr.tab`, `herdr.seen="0"` and `openherdr.create`. A new tab inherits the space's folder. The machine's default shell receives the optional start command through `terminal.send`. Quitting that command leaves a usable shell.

The desktop owns the layout document. Its adoption handler checks the live terminal and its labels, creates any missing groups with empty names, takes the new space's folder from the terminal and persists the placement. Until a window opens, the phone shows the live shell under **Unplaced terminals**. An isolated installed desktop adopted labeled terminals both at startup and with the window open. A desktop rename issued during a phone create survived adoption. See app `src/window.rs::{start_adoption,adopt_layout}`. [Desktop adoption capture](../app/src/test/resources/herdr-core/create-adoption.ndjson)

**Recover a create.** Before launching, OpenHerdr atomically stores the request ID, full backend identity, target, folder and command. A new shell's launch alias is its UUID with the hyphens removed. An explicit check uses `terminal.get` on that alias at the destination and verifies the address, request label and lifecycle. A timeout, mismatched record or inaccessible machine keeps the request pending. Older journals contain only a label, so a list can identify a candidate for a direct check. If a legacy candidate cannot be found, the request stays available for a later check or explicit abandonment. Abandoning forgets the request locally. Command submission is recorded before sending, so recovery can open a terminal whose command acknowledgement was lost without replaying the command.

**Known limitation for forwarded creates.** Recovery pins the SSH profile and gateway core instance, but addresses a forwarded machine by its registered name. Renaming a machine or reassigning that name can send a check or a confirmed retry to a different core. Inspect the original machine directly after a rename. Keep the pending request until its terminal has been accounted for.

**Rename and close.** `terminal.label {terminal,labels:{key:"value"}}` merges keys, and an empty value removes a key. This is reversible metadata. The launch alias has no rename RPC. Desktop pane rename edits `node.title`, and its derived `where` label describes space/tab names. `terminal.kill` ends the process even when kept. The record and captured screen remain inspectable while retained. `terminal.rm` removes a finished record and its staged files. Neither operation can restore a killed process. `keep` permits recovery after loss. It does not undo explicit kill or normal exit. For group closure, enumerate the affected programs (including dependent children), confirm, and reconcile any partial result. See `hc schema` for run/kill/rm/keep/label/put, app `src/window.rs::{close_terminals,write_where}`. [Kill, retained list, removal and not_found](../app/src/test/resources/herdr-core/lifecycle.ndjson)

## Output, input and files

- **Snapshots.** `terminal.read {terminal,lines:0}` returns the current screen as text. A positive count adds that many lines of history **above** the screen. Trim locally for a strict total of N lines. Inspect `complete`, `how` (`screen`, `history`, `stitched`) and optional `why`. For alternate-screen programs a history read can actively scroll and stitch. Busy, blocked or errored programs can yield just the screen with `complete:false`. Use zero for passive polling. There is no format selector for an ANSI snapshot. See `hc read --help`, core `api.rs::terminal_read`. [Screen and history replies](../app/src/test/resources/herdr-core/screen-input.ndjson)
- **Submit.** `terminal.send` waits for human draft/quiet protection, pastes the text, then submits. Default submit is CR after a gap. Templates may override the key and gap. Mode 2004 wraps text in ESC `[200~` and ESC `[201~`. Otherwise the paste is plain. Core strips embedded end markers. A blocked program refuses a normal send. Keep this protection. `started:false` means core did not observe a working transition. The captured PTY received the text and CR despite that result. Retrying or appending Enter could duplicate input. See `hc send --help`, core `input.rs::{paste,send_message}`. [Send and byte echo](../app/src/test/resources/herdr-core/screen-input.ndjson)
- **Keys.** One `terminal.keys` call accepted `enter esc tab up down left right ctrl+c shift+tab backspace`. In the probe's modes those produced CR, ESC, HT, CSI A/B/D/C, ETX, CSI Z and DEL. Use names so core can account for application cursor/keyboard modes. A framed interactive client doing paste-only input must itself honor the program's modes. See core `keys.rs::encode`. [Keys and received bytes](../app/src/test/resources/herdr-core/screen-input.ndjson)
- **Attachments.** The existing SFTP upload to `/tmp/openherdr-<user>/` (0700 directory, 0600 file) suffices when the terminal shares the SSH login's filesystem and can read the path. For forwarded `machine/tN` terminals, use `terminal.put {terminal,name,data}` with base64, up to 8 MiB raw, and insert its returned destination path into the draft. Name collisions get a suffix. The file is removed with the record. The framed chunk methods bind transfers to a connection and retain the total size cap. `file.write {path,data,on?}` targets an explicit path and can overwrite it. Neither upload submits input. See `hc put --help`, `hc schema`, core `put.rs`. [File exchanges](../app/src/test/resources/herdr-core/files.ndjson) · [Existing SFTP upload](../app/src/main/java/dev/cambraia/openherdr/ssh/SshSession.kt)

## Events, coexistence and open risks

Subscribe with `events.subscribe {}` **before** reading layout. Plain mode dedicates that connection to notifications. The reply contains `seq`, `terminals` and a null `channel`. The snapshot can include finished records. Framed mode delivers JSON lines on a stream channel. A docs-only filter excludes terminals. Use the unfiltered stream for the merged topology. Coalesce `created/finished/removed/lost/restarted`, `status/turn`, `labels/title/foreground/keep/size` into authoritative terminal refreshes. For `type:"doc"`, match `data.name` and refetch the owning machine's document. A layout event contains a revision, no document body and no terminal ID. [Captured notification stream](../app/src/test/resources/herdr-core/events.ndjson)

A quiet subscription sends `heartbeat` with the current sequence about every 15 s. On `missed`, discard obsolete deltas through the snapshot sequence and refetch terminals and watched documents. On EOF, reconnect with backoff, resubscribe and refetch. Core has no resume cursor or replay for a disconnected client. Sequence numbering restarts per core process. The isolated process ended at seq 14. After restart the subscription returned seq 0 and a retained finished record, followed by heartbeat 0. A separate `doc.get` still returned revision 1. Forwarded machine reconnections can also trigger `missed`. See core `schema/README.md` sections “Events” and “Documents”, `events.rs`. [Restart exchange](../app/src/test/resources/herdr-core/reconnect.ndjson)

**Client recommendation.** Keep one pinned SSH session per server and give each detected backend its own socket opener, decoder, subscription and capabilities. Probe TUI with its existing ping and core with plain hello. Publish either or both into the same workspace list, with their origin visible and independent reconnect state. Key navigation, drafts, seen state and notifications by profile, backend, backend instance and typed object ID. For core use `hello.core.id` (changes when core state is wiped) plus the full machine-qualified address. For TUI use its socket/session and pane ID. Keep desktop node IDs distinct from terminal addresses. A matching cwd, title or agent kind does not establish shared identity. [Current socket opener](../app/src/main/java/dev/cambraia/openherdr/ssh/SshSession.kt) · [Backend discovery fixture](../app/src/test/resources/herdr-core/discovery.ndjson)

Remaining integration checks are SSH discovery with custom runtime paths or forwarding restrictions and machine-qualified terminals on another filesystem. The fixtures cover local core behavior. Core chat needs a reliable per-terminal transcript reference before it can match TUI chat.
