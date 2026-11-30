package dev.cambraia.openherdr.data

import dev.cambraia.openherdr.protocol.AgentStatus
import dev.cambraia.openherdr.protocol.SocketStream
import dev.cambraia.openherdr.ssh.HostKeyPin
import dev.cambraia.openherdr.ssh.MemoryPinStore
import dev.cambraia.openherdr.ssh.QueueInputStream
import dev.cambraia.openherdr.ssh.SshFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import dev.cambraia.openherdr.protocol.StreamOpener
import dev.cambraia.openherdr.ssh.SocketUnavailable
import org.junit.Assert.assertThrows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** In-memory herdr: answers requests from [statuses] and lets tests push status events. */
private class FakeHerdr {
    val statuses = linkedMapOf("w1:p1" to "idle")

    /** Plain terminals in w2 and what each runs (null: shell prompt). */
    val plain = linkedMapOf<String, String?>("w2:p1" to "just qa-tunnel")
    @Volatile var tabLabel = "tunnel"
    val methods = CopyOnWriteArrayList<String>()
    private val subscribers = CopyOnWriteArrayList<QueueInputStream>()
    @Volatile var connected = true
    var afterCreate: (() -> Unit)? = null

    fun push(pane: String, status: String) {
        statuses[pane] = status
        val line = """{"event":"pane.agent_status_changed","data":{"pane_id":"$pane","agent_status":"$status"}}""" + "\n"
        subscribers.forEach { runCatching { it.sink.write(line.toByteArray()) } }
    }

    fun drop() {
        connected = false
        subscribers.forEach { it.close() }
    }

    fun link() = object : HerdrLink {
        override val isConnected get() = connected
        override fun close() = Unit
        override fun open(): SocketStream {
            check(connected) { "link down" }
            val replies = QueueInputStream()
            return object : SocketStream {
                override val input: InputStream = replies
                override val output: OutputStream = object : OutputStream() {
                    val buffer = ByteArrayOutputStream()
                    override fun write(b: Int) {
                        if (b == '\n'.code) handle(buffer.toString(), replies).also { buffer.reset() } else buffer.write(b)
                    }
                }
                override fun close() { subscribers.remove(replies); replies.close() }
            }
        }
    }

    private fun handle(request: String, replies: QueueInputStream) {
        val obj = Json.parseToJsonElement(request).jsonObject
        val id = obj["id"]!!.jsonPrimitive.content
        val method = obj["method"]!!.jsonPrimitive.content
        val params = obj["params"]?.jsonObject
        methods += listOfNotNull(method, params?.get("pane_id")?.jsonPrimitive?.content).joinToString(" ")
        val result = when (method) {
            "ping" -> """{"type":"pong","protocol":22}"""
            "agent.list" -> statuses.entries.joinToString(",", """{"type":"agent_list","agents":[""", "]}") { (pane, status) ->
                """{"pane_id":"$pane","workspace_id":"w1","tab_id":"w1:t1","terminal_id":"t-$pane","agent":"fake","agent_status":"$status"}"""
            }
            "workspace.list" -> """{"type":"workspace_list","workspaces":[{"workspace_id":"w1","number":1,"label":"demo"}]}"""
            "tab.list" -> """{"type":"tab_list","tabs":[{"tab_id":"w1:t1","workspace_id":"w1","number":1,"label":"1"},{"tab_id":"w2:t1","workspace_id":"w2","number":1,"label":"$tabLabel"}]}"""
            "pane.list" -> (statuses.keys.map { """{"pane_id":"$it","workspace_id":"w1","tab_id":"w1:t1","agent":"fake","agent_status":"${statuses[it]}"}""" } +
                plain.keys.map { """{"pane_id":"$it","workspace_id":"w2","tab_id":"w2:t1","agent_status":"unknown","cwd":"/tmp"}""" })
                .joinToString(",", """{"type":"pane_list","panes":[""", "]}")
            "pane.process_info" -> {
                val cmd = plain[params!!["pane_id"]!!.jsonPrimitive.content]
                val fg = if (cmd == null) """{"pid":10,"name":"zsh","cmdline":"zsh"}""" else """{"pid":11,"name":"just","cmdline":"$cmd"}"""
                """{"type":"pane_process_info","process_info":{"shell_pid":10,"foreground_processes":[$fg]}}"""
            }
            "workspace.create" -> {
                afterCreate?.invoke()
                """{"type":"workspace_created","root_pane":{"pane_id":"w1:p1"}}"""
            }
            "tab.rename" -> {
                tabLabel = params!!["label"]!!.jsonPrimitive.content
                """{"type":"ok"}"""
            }
            "events.subscribe" -> {
                subscribers += replies
                """{"type":"subscription_started"}"""
            }
            else -> """{"type":"ok"}"""
        }
        replies.sink.write("""{"id":"$id","result":$result}""".plus("\n").toByteArray())
        if (obj["method"]!!.jsonPrimitive.content != "events.subscribe") replies.close()
    }
}

class ConnectionManagerTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val profile = ServerProfile(name = "pc", host = "10.0.0.2", user = "user")
    private fun key(type: String, raw: String) = BackendId(profile.id, BackendKind.Tui, "default").key(type, raw)
    private val pin = HostKeyPin("ssh-ed25519", "AAAA")
    private val alerts = CopyOnWriteArrayList<AgentAlert>()

    @After
    fun tearDown() = scope.cancel()

    private fun manager(connector: Connector, pins: MemoryPinStore = MemoryPinStore()) =
        ConnectionManager(scope, connector, pins, { _, a -> alerts += a }, Dispatchers.IO, pollMillis = 60_000, livenessMillis = 50)

    private fun <T> waitFor(what: String, read: () -> T, done: (T) -> Boolean): T = runBlocking {
        withTimeout(5_000) {
            while (!done(read())) delay(20)
            read()
        }.also { assertTrue(what, done(it)) }
    }

    @Test fun sameSocketReconnectWithReusedIdsRejectsStaleWorkspaceTabAndPane() = runBlocking {
        var server = FakeHerdr()
        val m = manager({ server.link() })
        m.connect(profile)
        val old = waitFor("first generation", { m.snapshot.value }) { it.loaded }
        val tui = old.backends.single()
        server = FakeHerdr()
        m.connect(profile)
        val replacement = waitFor("next generation", { m.snapshot.value }) { it.tuiConnection > old.tuiConnection }
        assertEquals(tui, replacement.backends.single())
        assertEquals(old.panes.map { it.id }, replacement.panes.map { it.id })
        assertThrows(java.io.IOException::class.java) { runBlocking {
            m.createTab(tui, old.workspaces.first().id, null, "stale", old.tuiConnection)
        } }
        assertThrows(java.io.IOException::class.java) { runBlocking {
            m.createPane(tui, old.panes.first().id, "right", null, null, "stale", old.tuiConnection)
        } }
        assertThrows(java.io.IOException::class.java) { runBlocking {
            m.createWorkspace(tui, null, null, "stale", old.tuiConnection)
        } }
        assertTrue(server.methods.none { it.startsWith("workspace.create") || it.startsWith("tab.create") ||
            it.startsWith("pane.split") || it.startsWith("pane.send") })
    }

    @Test fun reconnectAfterCreationPreventsSendingItsStartCommand() {
        val original = FakeHerdr()
        val replacement = FakeHerdr()
        var server = original
        // Each channel resolves the socket again, just like SSH streamlocal forwarding.
        val link = object : HerdrLink by original.link() {
            override fun open() = server.link().open()
        }
        val m = manager({ link })
        m.connect(profile)
        val first = waitFor("original generation", { m.snapshot.value }) { it.loaded }
        original.afterCreate = {
            server = replacement
            m.connect(profile)
            waitFor<Snapshot>("replacement", { m.snapshot.value }) { it.tuiConnection > first.tuiConnection }
        }
        assertThrows(java.io.IOException::class.java) {
            runBlocking { m.createWorkspace(first.backends.single(), null, null, "original command", first.tuiConnection) }
        }
        assertTrue("workspace.create" in original.methods)
        assertTrue((original.methods + replacement.methods).none { it.startsWith("pane.send") })
    }

    @Test fun staleCreateDestinationCannotFallBackToConnectedTui() {
        val herdr = FakeHerdr()
        val manager = manager({ herdr.link() })
        manager.connect(profile)
        val tui = waitFor("loaded", { manager.snapshot.value }) { it.loaded }.backends.single()
        for (missing in listOf(tui.copy(instance = "old socket"), tui.copy(kind = BackendKind.Core))) {
            val create = assertThrows(java.io.IOException::class.java) {
                runBlocking { manager.createWorkspace(missing, null, null, "old command") }
            }
            assertTrue(create.message.orEmpty().contains("instance is disconnected"))
            val resolve = assertThrows(java.io.IOException::class.java) {
                runBlocking { manager.resolvePendingCreate(missing, "old request") }
            }
            assertTrue(resolve.message.orEmpty().contains("instance is disconnected"))
        }
        assertTrue(herdr.methods.none { it.startsWith("workspace.create") || it.startsWith("pane.send") })
    }

    @Test
    fun `unknown host waits for trust, then pins and connects`() {
        val herdr = FakeHerdr()
        val pins = MemoryPinStore()
        val m = manager({ p ->
            if (pins.get(p.target.hostId) == null) throw SshFailure.UnknownHostKey(p.target.hostId, pin)
            herdr.link()
        }, pins)
        m.connect(profile)
        val needs = waitFor("needs trust", { m.connection.value }) { it is Connection.NeedsTrust } as Connection.NeedsTrust
        assertEquals(pin, needs.failure.pin)

        m.trust(needs)
        assertEquals(pin, pins.get("10.0.0.2"))
        waitFor("connected", { m.connection.value }) { it is Connection.Connected }
        val snap = waitFor("loaded", { m.snapshot.value }) { it.loaded }
        assertEquals(listOf(key("pane", "w1:p1")), snap.agents.map { it.paneId })
    }

    @Test
    fun `changed host key is refused without retrying`() {
        val calls = AtomicInteger()
        val m = manager({ p ->
            calls.incrementAndGet()
            throw SshFailure.HostKeyChanged(p.target.hostId, pin, pin.copy(keyBase64 = "BBBB"))
        })
        m.connect(profile)
        waitFor("refused", { m.connection.value }) { it is Connection.Refused }
        Thread.sleep(300)
        assertEquals(1, calls.get())
    }

    @Test
    fun `rejected device key stops instead of hammering the server`() {
        val calls = AtomicInteger()
        val m = manager({ calls.incrementAndGet(); throw SshFailure.AuthRejected(RuntimeException("Auth fail")) })
        m.connect(profile)
        val failed = waitFor("failed", { m.connection.value }) { it is Connection.Failed } as Connection.Failed
        assertEquals(false, failed.retrying)
        Thread.sleep(300)
        assertEquals(1, calls.get())
    }

    @Test
    fun `status events refresh the snapshot and raise an alert when blocked`() {
        val herdr = FakeHerdr()
        val m = manager({ herdr.link() })
        m.connect(profile)
        waitFor("loaded", { m.snapshot.value }) { it.loaded }
        Thread.sleep(200) // let the per-pane subscription open
        herdr.push("w1:p1", "blocked")
        val snap = waitFor("blocked", { m.snapshot.value }) { s -> s.agents.any { it.status == AgentStatus.Blocked } }
        assertEquals(AgentStatus.Blocked, snap.agents.single().status)
        waitFor("alert", { alerts.toList() }) { it.isNotEmpty() }
        assertEquals(AgentAlert.Kind.NeedsInput, alerts.single().kind)
    }

    @Test
    fun `a dropped link reconnects`() {
        val links = AtomicInteger()
        var herdr = FakeHerdr()
        val m = manager({ links.incrementAndGet(); herdr = FakeHerdr(); herdr.link() })
        m.connect(profile)
        waitFor("connected", { m.connection.value }) { it is Connection.Connected }
        herdr.drop()
        waitFor("reconnected", { links.get() }) { it >= 2 }
        waitFor("connected again", { m.connection.value }) { it is Connection.Connected }
    }

    @Test
    fun openTuiPaneSurvivesRecoveryUntilListedClosed() {
        val first = FakeHerdr()
        val next = FakeHerdr()
        val count = AtomicInteger()
        val m = manager({ if (count.incrementAndGet() == 1) first.link() else next.link() })
        val pane = key("pane", "w2:p1")
        m.connect(profile)
        waitFor("pane open", { m.snapshot.value }) { it.panes.any { p -> p.id == pane } }
        first.drop()
        val offline = waitFor("pane offline", { m.snapshot.value }) { it.backends.isEmpty() }
        assertTrue(offline.panes.any { it.id == pane })
        assertThrows(java.io.IOException::class.java) { runBlocking { m.submit(pane, "hello") } }
        waitFor("same pane online", { m.snapshot.value }) { it.backends.isNotEmpty() && it.panes.any { p -> p.id == pane } }
        waitFor("subscribed", { next.methods.toList() }) { "events.subscribe" in it }
        next.plain.clear()
        next.push("w1:p1", "working")
        waitFor("confirmed removal", { m.snapshot.value }) { it.backends.isNotEmpty() && it.panes.none { p -> p.id == pane } }
    }

    @Test
    fun latePaneRequiresFreshGroupConfirmationAfterReconnect() {
        val first = FakeHerdr()
        val next = FakeHerdr().apply { plain["w2:p2"] = "late command" }
        val calls = AtomicInteger()
        val m = manager({ if (calls.getAndIncrement() == 0) first.link() else next.link() })
        val tab = key("tab", "w2:t1")
        m.connect(profile)
        val old = waitFor("initial tab", { m.snapshot.value }) { it.loaded }.groupClosePlan(tab, "tab")!!
        first.drop()
        val offline = waitFor("cached tab", { m.snapshot.value }) { it.backends.isEmpty() }
        assertEquals(null, offline.groupClosePlan(tab, "tab"))
        val current = waitFor("late pane", { m.snapshot.value }) { it.panes.any { p -> p.id == key("pane", "w2:p2") } }
        assertThrows(java.io.IOException::class.java) { runBlocking { m.closeGroup(tab, "tab", old) } }
        val displayed = Topology.build(current).flatMap { it.tabs }.single { it.tab.id == tab }.panes
        assertEquals(null, current.confirmDisplayedGroup(tab, "tab", displayed.take(1)))
        val plan = current.confirmDisplayedGroup(tab, "tab", displayed)!!
        assertEquals(setOf(key("pane", "w2:p1"), key("pane", "w2:p2")), plan.panes)
        // The PC changes membership before the next event reaches the phone.
        next.plain["w2:p3"] = "another command"
        assertThrows(java.io.IOException::class.java) { runBlocking { m.closeGroup(tab, "tab", plan) } }
        assertTrue("tab.close" !in next.methods)
        val fresh = waitFor("reconfirmed list", { m.snapshot.value }) { it.groupClosePlan(tab, "tab")?.panes?.size == 3 }
        runBlocking { m.closeGroup(tab, "tab", fresh.groupClosePlan(tab, "tab")!!) }
        assertTrue("tab.close" in next.methods)
    }

    @Test
    fun healthyReconnectResetsTransportBackoff() {
        val links = CopyOnWriteArrayList<FakeHerdr>()
        val attempts = CopyOnWriteArrayList<Int>()
        lateinit var m: ConnectionManager
        m = manager({
            attempts += (m.connection.value as Connection.Connecting).attempt
            FakeHerdr().also { links += it }.link()
        })
        m.connect(profile)
        repeat(2) { index ->
            waitFor("healthy link", { m.connection.value }) { it is Connection.Connected && links.size == index + 1 }
            links[index].drop()
            waitFor<Int>("new transport", { links.size }) { it == index + 2 }
        }
        assertEquals(listOf(0, 1, 1), attempts)
    }

    @Test
    fun standaloneDiscoveryWaitsForDelayedCoreWarning() {
        val tui = FakeHerdr().link()
        val release = java.util.concurrent.CountDownLatch(1)
        val link = object : HerdrLink by tui {
            override fun coreOpeners(explicit: String?): List<StreamOpener> {
                require(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                return listOf(StreamOpener { throw SocketUnavailable("/configured", java.io.IOException(), configured = true) })
            }
        }
        val m = manager({ link })
        m.connect(profile)
        try {
            val first = waitFor("TUI ready", { m.snapshot.value }) { it.loaded }
            assertEquals(setOf(BackendKind.Tui), first.probed)
        } finally {
            release.countDown()
        }
        val settled = waitFor("both probes finished", { m.snapshot.value }) { it.probed == BackendKind.entries.toSet() }
        assertTrue(settled.warnings.single().contains("/configured"))
        assertEquals(BackendKind.Tui, settled.backends.single().kind)
    }

    @Test
    fun missingTuiReturnsOnNormalPollOnSameSshLink() {
        val source = FakeHerdr().link()
        val absent = java.util.concurrent.atomic.AtomicBoolean()
        val probes = AtomicInteger()
        val connections = AtomicInteger()
        val link = object : HerdrLink by source {
            override fun open(): SocketStream {
                if (absent.get()) {
                    probes.incrementAndGet()
                    throw SocketUnavailable("/fixture/tui", java.io.IOException())
                }
                return source.open()
            }
        }
        val m = ConnectionManager(scope, { connections.incrementAndGet(); link }, MemoryPinStore(), { _, _ -> }, pollMillis = 40)
        m.connect(profile)
        waitFor("TUI listed", { m.snapshot.value }) { it.loaded }
        absent.set(true)
        waitFor("multiple absent probes", { probes.get() }) { it >= 4 }
        assertEquals(40L, m.absenceDelay(BackendKind.Tui, 6))
        absent.set(false)
        waitFor("same TUI online", { m.snapshot.value }) { it.backends.isNotEmpty() }
        assertEquals(1, connections.get())
    }

    @Test
    fun absentCoreReprobesMetadataAndLeavesTuiRevisionStable() {
        val tui = FakeHerdr().link()
        val metadata = AtomicInteger()
        val probes = AtomicInteger()
        val link = object : HerdrLink by tui {
            override fun coreOpeners(explicit: String?): List<StreamOpener> {
                metadata.incrementAndGet()
                return listOf(StreamOpener {
                    probes.incrementAndGet()
                    throw SocketUnavailable("/absent", java.io.IOException())
                })
            }
        }
        val m = ConnectionManager(scope, { link }, MemoryPinStore(), { _, _ -> }, pollMillis = 60)
        m.connect(profile)
        val snapshot = waitFor("both outcomes", { m.snapshot.value }) { it.loaded && it.probed.size == 2 }
        waitFor("three probes", { probes.get() }) { it >= 3 }
        assertTrue(metadata.get() >= 3)
        assertEquals(snapshot.revision, m.snapshot.value.revision)
        assertEquals(listOf(60L, 120L, 240L), (1..3).map { m.absenceDelay(BackendKind.Core, it) })
    }

    @Test
    fun `disconnect returns to idle and clears data`() {
        val herdr = FakeHerdr()
        val m = manager({ herdr.link() })
        m.connect(profile)
        waitFor("loaded", { m.snapshot.value }) { it.loaded }
        m.disconnect()
        assertEquals(Connection.Idle, m.connection.value)
        assertEquals(false, m.snapshot.value.loaded)
    }

    @Test
    fun `the snapshot holds tabs, plain panes and what they run`() {
        val herdr = FakeHerdr()
        herdr.plain["w2:p2"] = null
        val m = manager({ herdr.link() })
        m.connect(profile)
        val snap = waitFor("loaded", { m.snapshot.value }) { it.loaded }
        assertEquals(listOf("w1:p1", "w2:p1", "w2:p2").map { key("pane", it) }, snap.panes.map { it.id })
        assertEquals(listOf("w1:t1", "w2:t1").map { key("tab", it) }, snap.tabs.map { it.id })
        assertEquals("just qa-tunnel", snap.commands[key("pane", "w2:p1")])
        assertEquals(null, snap.commands[key("pane", "w2:p2")])
        // Agents are never asked for process info: their card shows the agent instead.
        val asked = herdr.methods.filter { it.startsWith("pane.process_info") }.toSet()
        assertEquals(setOf("pane.process_info w2:p1", "pane.process_info w2:p2"), asked)
    }

    @Test
    fun `a change reloads the snapshot without waiting for an event`() {
        val herdr = FakeHerdr()
        val m = manager({ herdr.link() })
        m.connect(profile)
        waitFor("loaded", { m.snapshot.value }) { it.loaded }
        runBlocking { m.renameTab(key("tab", "w2:t1"), "logs") }
        val snap = waitFor("renamed", { m.snapshot.value }) { s -> s.tabs.any { it.label == "logs" } }
        assertEquals("logs", snap.tabs.single { it.id == key("tab", "w2:t1") }.label)
    }
}
