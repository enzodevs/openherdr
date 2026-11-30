package dev.cambraia.openherdr.it

import dev.cambraia.openherdr.data.*
import dev.cambraia.openherdr.protocol.CoreClient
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
            assertEquals(expectedCore, coreOnly.backends.single().instance)
            assertTrue(coreOnly.warnings.isEmpty())
            manager.connect(profile.copy(coreSocketPath = File(stateDir,"absent.sock").absolutePath))
            val tuiOnly = withTimeout(10_000) { manager.snapshot.first { it.loaded && it.probed == BackendKind.entries.toSet() } }
            assertEquals(BackendKind.Tui, tuiOnly.backends.single().kind)
            assertTrue(tuiOnly.warnings.single().contains(File(stateDir, "absent.sock").absolutePath))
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
            val targetTab = snapshot.shellTargets.keys.single()
            val pane = manager.createShell(core, targetTab)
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

}
