package dev.cambraia.openherdr.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftsTest {
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()

    @Test
    fun recoveredTakeTargetsOpenedPaneWithoutExistingDraft() {
        val tag = folder.newFile("take.tag").apply { writeText("profile/w1:p1") }
        val destination = BackendId("profile", BackendKind.Tui, "/fixture/tui.sock").key("pane", "w1:p1")
        dev.cambraia.openherdr.voice.migrateTakeTag(tag, "profile/w1:p2", "wrong pane")
        dev.cambraia.openherdr.voice.migrateTakeTag(tag, "profile/w1:p1", destination)
        val drafts = mutableMapOf<String, String>()
        drafts[tag.readText()] = "recovered speech"
        assertEquals("recovered speech", drafts[destination])
    }

    @Test
    fun dictationIsAddedAfterWhatWasAlreadyWritten() {
        assertEquals("first take", Drafts.join("", " first take "))
        assertEquals("first take second take", Drafts.join("first take \n", "second take"))
        assertEquals("kept", Drafts.join("kept", "  "))
    }
}
