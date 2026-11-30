package dev.cambraia.openherdr.it

import dev.cambraia.openherdr.data.*
import dev.cambraia.openherdr.protocol.*
import dev.cambraia.openherdr.protocol.AgentStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import dev.cambraia.openherdr.protocol.HerdrClient
import dev.cambraia.openherdr.ssh.EcdsaIdentity
import dev.cambraia.openherdr.ssh.HostKeyPin
import dev.cambraia.openherdr.ssh.MemoryPinStore
import dev.cambraia.openherdr.ssh.SshFailure
import dev.cambraia.openherdr.ssh.SshSession
import dev.cambraia.openherdr.ssh.SshTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * End-to-end over a real sshd and a real herdr server. Needs scripts/it-sshd.sh running and a
 * herdr session with an agent labelled "fake" (scripts/fake-agent.sh). See AGENTS.md.
 */
class SshHerdrIntegrationTest {
    private val port = System.getenv("OPENHERDR_IT_PORT")?.toIntOrNull()
    private val stateDir = System.getenv("OPENHERDR_IT_DIR")?.let(::File)
    private val herdrSession = System.getenv("OPENHERDR_IT_HERDR_SESSION")

    @Before
    fun requireEnvironment() {
        assumeTrue("set OPENHERDR_IT_PORT and OPENHERDR_IT_DIR to run", port != null && stateDir != null)
    }

    private fun newIdentity(authorize: Boolean): EcdsaIdentity {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val identity = EcdsaIdentity(pair.public as ECPublicKey, pair.private, "openherdr-it")
        if (authorize) File(stateDir, "authorized_keys").appendText(identity.authorizedKeyLine + "\n")
        return identity
    }

    private val scratchCore get() = File(requireNotNull(stateDir), "run/herdr-core/fixture.sock").absolutePath.also {
        require(it == System.getenv("OPENHERDR_IT_CORE_SOCKET"))
    }

    private fun requireScratchTui(tui: BackendId): String {
        val home = File(requireNotNull(stateDir), "home").absolutePath
        require(System.getenv("OPENHERDR_IT_SFTP_HOME") == home && herdrSession == "oh-it") {
            "TUI mutation requires the isolated SFTP home and oh-it session"
        }
        require(tui.kind == BackendKind.Tui && tui.instance == "$home/.config/herdr/sessions/oh-it/herdr.sock") {
            "Selected TUI backend is outside the scratch session"
        }
        return home
    }

    private val target get() = SshTarget("127.0.0.1", port!!, requireNotNull(System.getProperty("user.name")), herdrSession)

    private fun expectedHostFingerprint(): String {
        val out = ProcessBuilder("ssh-keygen", "-lf", File(stateDir, "host_ed25519.pub").path).start()
            .inputStream.bufferedReader().readText()
        return out.split(" ")[1]
    }

    private fun pinnedStore(): MemoryPinStore {
        val store = MemoryPinStore()
        val unknown = runCatching { SshSession.connect(target, newIdentity(true), store) }.exceptionOrNull()
        store.put(target.hostId, (unknown as SshFailure.UnknownHostKey).pin)
        return store
    }

    @Test
    fun `first contact reports the server fingerprint and trusts nothing`() {
        val failure = runCatching { SshSession.connect(target, newIdentity(true), MemoryPinStore()) }.exceptionOrNull()
        assertTrue("got $failure", failure is SshFailure.UnknownHostKey)
        val pin = (failure as SshFailure.UnknownHostKey).pin
        assertEquals("ssh-ed25519", pin.keyType)
        assertEquals(expectedHostFingerprint(), pin.fingerprint)
        assertEquals("[127.0.0.1]:$port", failure.hostId)
    }

    @Test
    fun `a different pinned key is refused as changed`() {
        val store = pinnedStore()
        val real = store.get(target.hostId)!!
        val forged = java.util.Base64.getDecoder().decode(real.keyBase64).also { it[it.size - 1] = (it.last() + 1).toByte() }
        store.put(target.hostId, HostKeyPin(real.keyType, java.util.Base64.getEncoder().encodeToString(forged)))
        val failure = runCatching { SshSession.connect(target, newIdentity(true), store) }.exceptionOrNull()
        assertTrue("got $failure", failure is SshFailure.HostKeyChanged)
    }

    @Test
    fun `an unauthorized device key is rejected`() {
        val store = pinnedStore()
        val failure = runCatching { SshSession.connect(target, newIdentity(false), store) }.exceptionOrNull()
        assertTrue("got $failure", failure is SshFailure.AuthRejected)
    }

    @Test
    fun `hardware-style identity talks to herdr through streamlocal`() = runBlocking {
        require(!herdrSession.isNullOrBlank() && herdrSession != "default") { "Integration requires a named scratch TUI session" }
        val store = pinnedStore()
        SshSession.connect(target, newIdentity(true), store).use { session ->
            val client = HerdrClient(session, Dispatchers.IO)
            assertEquals(22, client.ping())

            val fake = client.agents().firstOrNull { it.agent == "fake" }
            assertTrue("start scripts/fake-agent.sh in the named test session", fake != null)
            val pane = fake!!.paneId
            val marker = "it-${System.nanoTime()}"

            val working = async(Dispatchers.IO) {
                withTimeout(10_000) { client.subscribe(listOf(pane)).first { it.paneId == pane && it.status == AgentStatus.Working } }
            }
            delay(500) // let the subscription start before triggering the change
            client.submit(pane, marker)
            assertEquals(AgentStatus.Working, working.await().status)

            withTimeout(10_000) {
                while (!client.read(pane, 40).text.contains("got: $marker")) delay(200)
            }
        }
    }
    @Test
    fun `socket absence and forwarding policy have distinct errors`() {
        val dir = requireNotNull(stateDir)
        require(!herdrSession.isNullOrBlank() && herdrSession != "default")
        val store = pinnedStore()
        SshSession.connect(target, newIdentity(true), store).use { session ->
            val missing = session.coreOpeners(File(dir, "absent.sock").absolutePath).single()
            org.junit.Assert.assertThrows(dev.cambraia.openherdr.ssh.SocketUnavailable::class.java) { missing.open().close() }
        }
        val restricted = newIdentity(false)
        File(dir, "authorized_keys").appendText("no-port-forwarding " + restricted.authorizedKeyLine + "\n")
        SshSession.connect(target, restricted, store).use { session ->
            org.junit.Assert.assertThrows(dev.cambraia.openherdr.ssh.ForwardDenied::class.java) { session.open().close() }
        }
    }

    @Test
    fun defaultDiscoveryDoesNotReadRemoteConfig() {
        assumeTrue("requires isolated SFTP home", System.getenv("OPENHERDR_IT_SFTP_HOME") != null)
        val dir = File(requireNotNull(System.getenv("OPENHERDR_IT_SFTP_HOME")))
        require(dir == File(requireNotNull(stateDir), "home"))
        val config = File(dir, ".config/herdr-core/config.toml").toPath()
        val attributes = java.nio.file.Files.getFileAttributeView(config, java.nio.file.attribute.BasicFileAttributeView::class.java)
        attributes.setTimes(null, java.nio.file.attribute.FileTime.fromMillis(1000), null)
        val access = attributes.readAttributes().lastAccessTime()
        val pins = pinnedStore()
        SshSession.connect(target, newIdentity(true), pins).use { session ->
            require(session.files.home == dir.absolutePath)
            // Inspect candidates only. Neither default socket is opened.
            assertEquals(2, session.coreOpeners(null).size)
        }
        assertEquals(access, attributes.readAttributes().lastAccessTime())
    }

    @Test
    fun `either backend can be absent without hiding the other`() = runBlocking {
        val expectedCore = System.getenv("OPENHERDR_IT_CORE_ID")
        assumeTrue("requires scripts/run-it.sh --isolated", expectedCore != null)
        val profile = ServerProfile(name = "standalone", host = target.host, port = target.port, user = target.user,
            herdrSession = herdrSession, coreSocketPath = scratchCore)
        val pins = pinnedStore()
        val identity = newIdentity(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = ConnectionManager(scope, { p -> SshSession.connect(p.target, identity, pins) }, pins, { _, _ -> })
        try {
            manager.connect(profile.copy(herdrSession = "absent"))
            val coreOnly = withTimeout(10_000) { manager.snapshot.first { it.loaded && it.probed == BackendKind.entries.toSet() } }
            assertEquals(coreOnly.backends.toList(), coreOnly.createDestinations(CreateObject.Workspace))
            assertEquals(expectedCore, coreOnly.backends.single().instance)
            assertTrue(coreOnly.warnings.isEmpty())
            manager.connect(profile.copy(coreSocketPath = File(stateDir,"absent.sock").absolutePath))
            val tuiOnly = withTimeout(10_000) { manager.snapshot.first { it.loaded && it.probed == BackendKind.entries.toSet() } }
            assertEquals(tuiOnly.backends.toList(), tuiOnly.createDestinations(CreateObject.Workspace))
            assertEquals(BackendKind.Tui, tuiOnly.backends.single().kind)
            assertTrue(tuiOnly.warnings.single().contains(File(stateDir, "absent.sock").absolutePath))
            val tui = tuiOnly.createDestinations(CreateObject.Workspace).single()
            val scratchHome = requireScratchTui(tui)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                requireScratchTui(tui.copy(instance = "$scratchHome/.config/herdr/herdr.sock"))
            }
            val first = manager.createWorkspace(tui, "TUI fixture", scratchHome, "printf 'tui-%s\\n' ready", tuiOnly.tuiConnection)
            assertEquals(tui, BackendId.parse(first, "pane").first)
            withTimeout(8_000) { while ("tui-ready" !in manager.read(first).text) delay(50) }
        } finally {
            manager.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun lostEstablishedCoreReprobesOnSamePinnedLink() = runBlocking {
        assumeTrue("requires isolated core", System.getenv("OPENHERDR_IT_CORE_ID") != null)
        val pins = pinnedStore()
        val identity = newIdentity(true)
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val lost = java.util.concurrent.atomic.AtomicBoolean()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = ConnectionManager(scope, { profile ->
            val ssh = SshSession.connect(profile.target, identity, pins)
            object : HerdrLink by ssh {
                override fun coreOpeners(explicit: String?): List<dev.cambraia.openherdr.protocol.StreamOpener> {
                    require(explicit == scratchCore)
                    val generation = opens.incrementAndGet()
                    val real = ssh.coreOpeners(explicit).single()
                    return listOf(dev.cambraia.openherdr.protocol.StreamOpener {
                        if (generation == 1 && lost.get()) throw dev.cambraia.openherdr.ssh.SocketUnavailable(requireNotNull(explicit), java.io.IOException(), true)
                        real.open()
                    })
                }
            }
        }, pins, { _, _ -> }, pollMillis = 100)
        try {
            manager.connect(ServerProfile(name = "recovery", host = target.host, port = target.port, user = target.user,
                herdrSession = herdrSession, coreSocketPath = scratchCore))
            val healthy = withTimeout(10_000) { manager.snapshot.first { it.backends.size == 2 } }
            lost.set(true)
            val recovered = withTimeout(10_000) { manager.snapshot.first { opens.get() >= 2 && it.backends.size == 2 } }
            assertEquals(healthy.tuiConnection, recovered.tuiConnection)
            assertEquals(healthy.tuiRevision, recovered.tuiRevision)
        } finally {
            manager.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `connects to both backends and routes shell actions over one pinned session`() = runBlocking {
        val expectedCore = System.getenv("OPENHERDR_IT_CORE_ID")
        assumeTrue("requires scripts/run-it.sh --isolated", expectedCore != null)
        require(!herdrSession.isNullOrBlank() && herdrSession != "default")
        val profile = ServerProfile(id = "fixture", name = "SSH test", host = target.host, port = target.port,
            user = target.user, herdrSession = herdrSession, coreSocketPath = scratchCore)
        val pins = pinnedStore()
        val identity = newIdentity(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val links = java.util.concurrent.atomic.AtomicInteger()
        lateinit var ssh: SshSession
        val manager = ConnectionManager(scope, { p ->
            links.incrementAndGet()
            SshSession.connect(p.target, identity, pins).also { connection ->
                require(connection.files.home == System.getenv("OPENHERDR_IT_SFTP_HOME"))
                ssh = connection
            }
        }, pins, { _, _ -> }, pollMillis = 120_000)
        try {
            manager.connect(profile)
            val snapshot = withTimeout(20_000) { manager.snapshot.first { it.backends.size == 2 } }
            val core = snapshot.backends.single { it.kind == BackendKind.Core }
            assertEquals(expectedCore, core.instance)
            assertTrue(snapshot.agents.any { it.agent == "fake" })
            val targetTab = snapshot.shellTargets.entries.single { it.value == ShellTarget(null, "sp1", "tb1") }.key
            val pane = manager.createShell(core, targetTab, "printf 'shell-%s\\n' started")
            withTimeout(8_000) { while ("shell-started" !in manager.read(pane).text) delay(50) }
            val (instance, address) = BackendId.parse(pane, "pane")
            assertEquals(core, instance)
            val observer = CoreClient(ssh.coreOpeners(scratchCore).single())
            assertEquals(expectedCore, observer.hello())
            assertEquals("tb1", observer.get(address)["labels"]!!.jsonObject["herdr.tab"]!!.jsonPrimitive.content)
            assertTrue(manager.snapshot.value.panes.any { it.id == pane })
            manager.submit(pane, "printf 'sent-%s\\n' fixture")
            withTimeout(8_000) { while ("sent-fixture" !in manager.read(pane).text) delay(50) }
            manager.sendKeys(pane, listOf("e","c","h","o","space","k","e","y","s","enter"))
            withTimeout(8_000) { while (manager.read(pane).text.lines().none { it.trim() == "keys" }) delay(50) }

            // Mutate through a separate client on the same session. Only the core subscription
            // can make the board observe this before the two-minute poll.
            observer.label(address, "openherdr.session.kind", "pi")
            observer.label(address, "openherdr.session.value", "/tmp/fixture.jsonl")
            withTimeout(10_000) { manager.snapshot.first { s -> s.agents.any { it.paneId == pane && it.session?.value == "/tmp/fixture.jsonl" } } }
            manager.submit(pane, """printf '\033]7501;state=working:app=fixture\007\033]7501;state=done:app=fixture\007'""")
            withTimeout(10_000) { manager.snapshot.first { s -> s.agents.any { it.paneId == pane && it.status == AgentStatus.Done } } }
            manager.markSeen(pane, manager.snapshot.value.turns.getValue(pane))
            withTimeout(10_000) { manager.snapshot.first { s -> s.agents.any { it.paneId == pane && it.status == AgentStatus.Idle } } }
            manager.closePane(pane, manager.coreClosePlan(pane).keys)
            withTimeout(10_000) { manager.snapshot.first { s -> s.panes.none { it.id == pane } } }
            assertEquals("finished", observer.get(address)["state"]!!.jsonPrimitive.content)
            assertEquals(1, links.get())
        } finally {
            manager.disconnect()
            scope.cancel()
        }
    }

    @Test fun desktopAdoptsPhoneCreatesAcrossWindowOpenAndConcurrentRename() = runBlocking {
        val expected = System.getenv("OPENHERDR_IT_CORE_ID")
        assumeTrue("requires isolated core and TUI", expected != null)
        val scratch = requireNotNull(stateDir)
        val home = File(scratch, "home")
        require(System.getenv("OPENHERDR_IT_SFTP_HOME") == home.path && herdrSession == "oh-it")
        val appHome = System.getenv("OPENHERDR_IT_APP_HOME")?.let(::File)
        require(appHome == null || appHome == File(scratch, "desktop"))
        val agent = File(home, "report-agent.sh").apply {
            writeText("#!/bin/sh\nprintf '\\033]7501;state=working:app=fixture\\007'\necho agent-ready\nread -r reply\necho agent-finished\n")
        }
        val pins = pinnedStore()
        val identity = newIdentity(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val phoneSends = java.util.concurrent.atomic.AtomicInteger()
        val beforeRun = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val duringRun = java.util.concurrent.atomic.AtomicReference<((SocketStream) -> Unit)?>()
        lateinit var observer: CoreClient
        val manager = ConnectionManager(scope, { profile ->
            val ssh = SshSession.connect(profile.target, identity, pins)
            require(ssh.files.home == home.path)
            val opener = ssh.coreOpeners(scratchCore).single()
            observer = CoreClient(opener)
            object : HerdrLink by ssh {
                override fun coreOpeners(explicit: String?): List<StreamOpener> {
                    require(explicit == scratchCore)
                    return listOf(StreamOpener {
                        val stream = opener.open()
                        object : SocketStream by stream {
                            override val output = object : java.io.FilterOutputStream(stream.output) {
                                override fun write(bytes: ByteArray, off: Int, len: Int) {
                                    val rpc = Json.parseToJsonElement(bytes.decodeToString(off, off + len)).jsonObject
                                    if (rpc.string("method") == "terminal.send") phoneSends.incrementAndGet()
                                    check(rpc.string("method") != "doc.set") { "Phone attempted a desktop document write" }
                                    if (rpc.string("method") == "terminal.run") beforeRun.getAndSet(null)?.invoke()
                                    out.write(bytes, off, len)
                                    if (rpc.string("method") == "terminal.run") {
                                        out.flush()
                                        duringRun.getAndSet(null)?.invoke(stream)
                                    }
                                }
                            }
                        }
                    })
                }
            }
        }, pins, { _, _ -> })
        fun desktop(vararg args: String): String {
            val proc = ProcessBuilder(listOf("herdr-app") + args).apply {
                directory(home)
                environment().apply {
                    clear()
                    put("HOME", home.path)
                    put("HERDR_APP_HOME", requireNotNull(appHome).path)
                    put("HC_SOCKET", scratchCore)
                    put("HC_SESSION", "fixture")
                    put("XDG_RUNTIME_DIR", File(scratch, "run").path)
                    put("XDG_STATE_HOME", File(scratch, "state").path)
                    put("XDG_CONFIG_HOME", File(home, ".config").path)
                    put("HERDR_TELEMETRY", "0")
                }
                redirectErrorStream(true)
            }.start()
            val text = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { text }
            return text
        }

        try {
            manager.connect(ServerProfile(name = "create", host = target.host, port = target.port, user = target.user,
                herdrSession = herdrSession, coreSocketPath = scratchCore))
            val snapshot = withTimeout(20_000) { manager.snapshot.first { it.backends.size == 2 } }
            val core = snapshot.backends.single { it.kind == BackendKind.Core }
            assertEquals(expected, observer.hello())
            assertEquals(listOf(BackendKind.Tui, BackendKind.Core), snapshot.createDestinations(CreateObject.Workspace).map { it.kind })
            requireScratchTui(snapshot.backends.single { it.kind == BackendKind.Tui })
            assertEquals(expected, core.instance)
            val original = observer.layout(null)
            duringRun.set { stream ->
                // Discard a successful real reply so the shell exists before the destination check.
                val reply = Json.parseToJsonElement(stream.input.bufferedReader().readLine()).jsonObject
                assertTrue("result" in reply)
                throw java.io.IOException("Fixture withheld the create acknowledgement")
            }
            val lost = org.junit.Assert.assertThrows(CreationUncertain::class.java) {
                runBlocking { manager.createWorkspace(core, null, home.path, "sh ${agent.path}") }
            }
            val pending = manager.pendingCreates(core.profile).single()
            assertEquals(lost.requestId, pending.requestId)
            assertEquals(core, pending.backend)
            assertEquals(home.path, pending.folder)
            assertEquals("sh ${agent.path}", pending.command)
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                runBlocking { manager.resolvePendingCreate(core.copy(instance = "stale"), lost.requestId) }
            }
            val alias = requireNotNull(pending.terminalName)
            observer.submit(alias, "cat")
            withTimeout(10_000) {
                while (observer.get(alias)["foreground"]?.jsonObject?.string("name") != "cat") delay(50)
            }
            val first = manager.resolvePendingCreate(pending.backend, pending.requestId)
            assertEquals(0, phoneSends.get())
            val manual = manager.pendingCreates(core.profile).single()
            assertEquals(BackendId.parse(first, "pane").second, manual.inspectedAddress)
            assertEquals(pending.command, manual.command)
            observer.keys(alias, listOf("ctrl+d")) // EOF at cat's empty input line returns to the original shell
            val originalShellPid = requireNotNull(observer.get(alias).string("pid"))
            withTimeout(10_000) {
                while (observer.get(alias)["foreground"]?.jsonObject?.string("pid") != originalShellPid) delay(50)
            }
            // Simulate the user's manual entry after inspection, using the separate fixture client.
            observer.submit(alias, requireNotNull(manual.command))
            manager.abandonPendingCreate(pending.requestId)
            val raw = BackendId.parse(first, "pane").second
            val shell = observer.get(raw)
            val labels = shell.getValue("labels").jsonObject
            val spaceId = labels.getValue("herdr.space").jsonPrimitive.content
            val tabId = labels.getValue("herdr.tab").jsonPrimitive.content
            assertEquals(raw, observer.get(requireNotNull(shell.string("name"))).string("address"))
            assertEquals(JsonPrimitive(true), shell["keep"])
            assertEquals(home.path, shell.string("cwd"))
            assertEquals("0", labels.string("herdr.seen"))
            val seed = snapshot.spaceTargets.entries.single { it.value == SpaceTarget(null, "sp1") }.key
            val closedTab = manager.createTab(core, seed, null, null)
            assertEquals(original, observer.layout(null))
            withTimeout(10_000) { manager.snapshot.first { s -> s.agents.any { it.paneId == first && it.status == AgentStatus.Working } } }
            manager.submit(first, "quit")
            withTimeout(10_000) { while ("agent-finished" !in manager.read(first).text) delay(50) }
            manager.submit(first, "printf 'back-%s\\n' shell")
            withTimeout(10_000) { while ("back-shell" !in manager.read(first).text) delay(50) }

            if (appHome != null) {
                File(appHome, "open-window").createNewFile()
                suspend fun adopted(pane: String): SpaceTarget = withTimeout(30_000) {
                    val placed = manager.snapshot.first { snap ->
                        snap.panes.any { it.id == pane && it.workspaceId in snap.spaceTargets }
                    }
                    placed.spaceTargets.getValue(placed.panes.single { it.id == pane }.workspaceId)
                }
                assertEquals(SpaceTarget(null, spaceId), adopted(first))
                assertEquals(SpaceTarget(null, "sp1"), adopted(closedTab))
                val group = observer.layout(null)!!.objects("spaces").single { it.string("id") == spaceId }
                assertEquals("", group.string("name").orEmpty())
                assertEquals(home.path, group.string("folder"))
                assertEquals(tabId, group.objects("tabs").single().string("id"))
                assertEquals("", group.objects("tabs").single().string("name").orEmpty())
                val workspace = manager.snapshot.value.panes.single { it.id == first }.workspaceId

                // Send the desktop rename after the phone's run is on the wire,
                // before the phone consumes its reply. Desktop owns both layout edits.
                duringRun.set { desktop("do", "tab.rename", "--id", tabId, "--name", "Desktop racing rename") }
                val second = manager.createTab(core, workspace, null, "printf 'tab-%s\\n' started")
                assertEquals(SpaceTarget(null, spaceId), adopted(second))
                withTimeout(10_000) { while ("tab-started" !in manager.read(second).text) delay(50) }
                val openSpace = manager.createWorkspace(core, null, home.path, null)
                assertTrue(adopted(openSpace).space != spaceId)
                val openTab = observer.get(BackendId.parse(second, "pane").second)
                    .getValue("labels").jsonObject.string("herdr.tab")
                val tabs = observer.layout(null)!!.objects("spaces").single { it.string("id") == spaceId }.objects("tabs")
                assertEquals(setOf(tabId, openTab), tabs.map { it.string("id") }.toSet())
                assertEquals("", tabs.single { it.string("id") == openTab }.string("name").orEmpty())
                assertEquals("Desktop racing rename", tabs.single { it.string("id") == tabId }.string("name"))
                assertTrue("Desktop racing rename" in desktop("ls"))
            }
            // Hold the original registration until the retry has already seen not_found.
            // Both runs then contend for the same alias on the installed core.
            val sendsBeforeRetry = phoneSends.get()
            beforeRun.set { throw java.io.IOException("Fixture delayed registration") }
            val delayed = org.junit.Assert.assertThrows(CreationUncertain::class.java) {
                runBlocking { manager.createWorkspace(core, null, home.path, "saved example command") }
            }
            org.junit.Assert.assertThrows(CreationUncertain::class.java) {
                runBlocking { manager.resolvePendingCreate(core, delayed.requestId) }
            }
            val originalRequest = manager.pendingCreates(core.profile).single()
            assertTrue(originalRequest.retryAvailable)
            beforeRun.set {
                runBlocking {
                    observer.run(originalRequest.target.space, originalRequest.target.tab, null,
                        originalRequest.folder, originalRequest.requestId, requireNotNull(originalRequest.terminalName))
                }
            }
            val retried = manager.retryPendingCreate(core, originalRequest.requestId)
            val matches = observer.list(all = true).objects("terminals").filter {
                it["labels"]?.jsonObject?.string("openherdr.create") == originalRequest.requestId
            }
            assertEquals(BackendId.parse(retried, "pane").second, matches.single().string("address"))
            assertEquals(sendsBeforeRetry, phoneSends.get())
            assertEquals(snapshot.workspaces.filter { BackendId.parse(it.id, "space").first.kind == BackendKind.Tui },
                manager.snapshot.value.workspaces.filter { BackendId.parse(it.id, "space").first.kind == BackendKind.Tui })
        } finally {
            manager.disconnect()
            scope.cancel()
        }
    }
}
