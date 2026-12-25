package com.aemake.brontoplayer.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackStackTest {

    @Test
    fun `the library is never popped`() {
        val stack = BackStack()
        assertFalse(stack.canPop)
        assertTrue(stack.pop().isEmpty())
        assertEquals(Route.Library, stack.current)
    }

    @Test
    fun `opening a player already in the history returns to it`() {
        val stack = BackStack()
        stack.openPlayer("a")
        stack.push(Route.Bookmarks("a"))
        val dropped = stack.openPlayer("a")
        assertEquals(1, dropped.size)
        assertEquals(Route.Player("a"), stack.current)
        stack.pop()
        assertEquals(Route.Library, stack.current)
    }

    @Test
    fun `history survives saving and restoring`() {
        val stack = BackStack()
        stack.openPlayer("content://x/document/a%3Ab")
        stack.push(Route.Bookmarks("content://x/document/a%3Ab"))
        val saved = with(BackStack.Saver) { SaverScope { true }.save(stack) }
        val restored = BackStack.Saver.restore(saved!!)!!
        assertEquals(stack.current, restored.current)
        assertEquals(stack.currentKey, restored.currentKey)
        restored.pop()
        assertEquals(Route.Player("content://x/document/a%3Ab"), restored.current)
    }
}
