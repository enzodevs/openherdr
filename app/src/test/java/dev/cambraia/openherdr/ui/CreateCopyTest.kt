package dev.cambraia.openherdr.ui

import dev.cambraia.openherdr.data.BackendKind
import dev.cambraia.openherdr.protocol.Agent
import org.junit.Assert.assertEquals
import org.junit.Test

class CreateCopyTest {
    private fun agent(id: String?) = Agent(paneId = "p", workspaceId = "w", tabId = "t", terminalId = "x", agent = id)

    @Test fun startCommandsAreSeenAgentsMostUsedFirstAndOnlyPlainWords() {
        val seen = listOf("codex", "claude", "pi", "claude", null, "rm -rf /", "Claude", "pi", "claude", "agy")
        assertEquals(listOf("claude", "pi", "agy", "codex"), startCommandSuggestions(seen.map(::agent)))
        assertEquals(listOf("claude"), startCommandSuggestions(seen.map(::agent), limit = 1))
        assertEquals(emptyList<String>(), startCommandSuggestions(emptyList()))
    }

    @Test fun emptyBoardNamesOnlyTheBackendsThatAreThere() {
        assertEquals("Create one here or in herdr.", emptyBody(true, setOf(BackendKind.Tui), canCreate = true))
        assertEquals("Create one here, in herdr or in Herdr desktop.", emptyBody(true, BackendKind.entries.toSet(), canCreate = true))
        assertEquals("Start a terminal in Herdr desktop to see it here.", emptyBody(true, setOf(BackendKind.Core), canCreate = false))
        assertEquals("Reconnecting. Workspaces appear when the server is back.", emptyBody(false, setOf(BackendKind.Tui), canCreate = false))
    }
}

class CreateRecoveryTest {
    private val tui = dev.cambraia.openherdr.data.BackendId("p", BackendKind.Tui, "tui")
    private val core1 = dev.cambraia.openherdr.data.BackendId("p", BackendKind.Core, "core-1")
    private val core2 = core1.copy(instance = "core-2")
    private val elsewhere = core1.copy(profile = "other")

    @Test fun reachIsPinnedToTheInstance() {
        assertEquals(Reach.Ready, reach(core1, setOf(tui, core1)))
        assertEquals(Reach.Restarted, reach(core1, setOf(tui, core2)))
        assertEquals(Reach.Waiting, reach(core1, setOf(tui, elsewhere)))
        assertEquals(Reach.Waiting, reach(core1, emptySet()))
    }

    @Test fun aDroppedDesktopNeverFallsBackToTerminal() {
        // Fresh create: Desktop chosen, Desktop gone, Terminal still up.
        val fresh = createBlocker(core1, null, listOf(tui), setOf(tui), offered = 2)
        org.junit.Assert.assertNotNull(fresh)
        assertEquals(null, createBlocker(core1, null, listOf(tui, core1), setOf(tui, core1), offered = 2))
        assertEquals("Herdr desktop restarted. Tap Desktop to use it again.",
            createBlocker(core1, null, listOf(tui, core2), setOf(tui, core2), offered = 2))
        // Check again: only the original instance may answer, whatever else is connected.
        val pending = Unconfirmed(core1, "req")
        assertEquals(null, createBlocker(core1, pending, listOf(tui, core1), setOf(tui, core1), offered = 2))
        org.junit.Assert.assertTrue(createBlocker(tui, pending, listOf(tui), setOf(tui), offered = 2)!!.startsWith("Waiting for Herdr desktop"))
        org.junit.Assert.assertTrue(createBlocker(core2, pending, listOf(tui, core2), setOf(tui, core2), offered = 2)!!.contains("can no longer be checked"))
    }

    @Test fun desktopOnlyReplacementPreservesTypedFieldsAndCannotRebindPending() {
        val fields = CreateFields(core1, 7, cwd = "/work", command = "codex")
        val replacement = fields.singleReplacement(listOf(core2), null)
        assertEquals(core2, replacement)
        val rebound = fields.copy(destination = replacement)
        assertEquals("/work", rebound.cwd)
        assertEquals("codex", rebound.command)
        assertEquals(null, createBlocker(rebound.destination, null, listOf(core2), setOf(core2), offered = 1))
        assertEquals(null, fields.singleReplacement(listOf(core2), Unconfirmed(core1, "req")))
    }

    @Test fun identicalShellCommandsInDifferentOfflineTabsHaveDistinctDestinations() {
        val request = dev.cambraia.openherdr.data.PendingCreate("request-a", core1, dev.cambraia.openherdr.data.CreateObject.Shell,
            dev.cambraia.openherdr.data.ShellTarget("worker", "space", "tab-a"), "/repo", "codex")
        val other = request.copy(requestId = "request-b", target = request.target.copy(tab = "tab-b"))
        val offline = dev.cambraia.openherdr.data.Snapshot()
        assertEquals("worker · space / tab-a · request-a", pendingDestination(request, offline))
        assertEquals("worker · space / tab-b · worker/t4", pendingDestination(other.copy(inspectedAddress = "worker/t4"), offline))
    }

    @Test fun pendingRowSaysWhatCanBeDoneNow() {
        val request = dev.cambraia.openherdr.data.PendingCreate("req", core1, dev.cambraia.openherdr.data.CreateObject.Workspace,
            dev.cambraia.openherdr.data.ShellTarget(null, "sp", "tb"), "/home/u/app", "codex")
        org.junit.Assert.assertTrue(pendingAdvice(request, Reach.Ready).contains("Forget only clears this note"))
        assertEquals("Waiting for Herdr desktop to reconnect before it can be checked.", pendingAdvice(request, Reach.Waiting))
        org.junit.Assert.assertTrue(pendingAdvice(request, Reach.Restarted).contains("no longer be checked"))
    }
}
