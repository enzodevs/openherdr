package dev.cambraia.openherdr.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CreateDefaultsTest {
    private val tui = BackendId("p", BackendKind.Tui, "tui")
    private val core = BackendId("p", BackendKind.Core, "core-1")

    @Test fun rememberedKindWinsOnlyWhileItCanCreate() {
        assertEquals(core, CreateDefaults.pick(listOf(tui, core), BackendKind.Core))
        assertEquals(tui, CreateDefaults.pick(listOf(tui, core), null))
        assertEquals(tui, CreateDefaults.pick(listOf(tui), BackendKind.Core))
        assertEquals(core, CreateDefaults.pick(listOf(core), BackendKind.Tui))
        assertNull(CreateDefaults.pick(emptyList(), BackendKind.Core))
    }
}
