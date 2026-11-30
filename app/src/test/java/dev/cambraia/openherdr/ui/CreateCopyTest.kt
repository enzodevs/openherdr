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
