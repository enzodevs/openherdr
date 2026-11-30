package dev.cambraia.openherdr.ui

import dev.cambraia.openherdr.transcript.ChatItem
import org.junit.Assert.assertEquals
import org.junit.Test

class PanePresentationTest {
    @Test fun unchangedChatReplyCannotAcknowledgeNewTurn() {
        val first = LoadedTurn("pane", 1)
        val second = LoadedTurn("pane", 2)
        val items = listOf(ChatItem.Assistant("a", "first reply"))
        val ready = ChatState.Loading.update(items, first)
        assertEquals(first, ready.update(items, second).loaded)
        assertEquals(second, ready.update(items + ChatItem.Assistant("b", "next reply"), second).loaded)
    }

    @Test fun failedReadBackgroundAndStaleContentLeaveTurnUnseen() {
        val acknowledged = mutableListOf<Long>()
        fun render(loaded: LoadedTurn?, resumed: Boolean, pane: String = "opened") {
            loaded.visibleTurn(pane, 2, resumed)?.let(acknowledged::add)
        }
        render(null, true) // read failed, no content to present
        render(LoadedTurn("opened", 2), false)
        render(LoadedTurn("opened", 1), true)
        render(LoadedTurn("other", 2), true)
        assertEquals(emptyList<Long>(), acknowledged)
        render(LoadedTurn("opened", 2), true)
        assertEquals(listOf(2L), acknowledged)
    }
}
