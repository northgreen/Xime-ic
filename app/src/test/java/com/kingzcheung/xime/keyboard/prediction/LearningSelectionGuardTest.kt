package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.*
import org.junit.Test

class LearningSelectionGuardTest {
    @Test fun `old composing callback cannot restore a region ended by a newer write`() {
        val guard = LearningSelectionGuard().apply { reset(10, 10) }
        guard.noteWrite(2, composing = true)
        guard.noteWrite(1)
        assertTrue(guard.onSelection(10, 10, 12, 12, 10))
        guard.noteWrite(2, composing = true)
        assertEquals(13, guard.expectedCursor)
        assertTrue(guard.onSelection(12, 12, 11, 11, -1))
        assertTrue(guard.onSelection(11, 11, 13, 13, 11))
    }
    @Test fun `exact and coalesced writes remain trusted without a time heuristic`() {
        val guard = LearningSelectionGuard().apply { reset(0, 0) }
        guard.noteWrite(1); guard.noteWrite(1); guard.noteWrite(1)
        assertTrue(guard.onSelection(0, 0, 2, 2, -1))
        assertEquals(3, guard.expectedCursor)
        guard.noteWrite(1)
        assertTrue(guard.onSelection(2, 2, 4, 4, -1))
        assertEquals(4, guard.expectedCursor)
    }

    @Test fun `opposite or excessive movement is never swallowed by recent writes`() {
        val guard = LearningSelectionGuard().apply { reset(10, 10) }
        guard.noteWrite(1)
        assertFalse(guard.onSelection(10, 10, 9, 9, -1))
        guard.noteWrite(1)
        assertFalse(guard.onSelection(9, 9, 20, 20, -1))
    }

    @Test fun `selection and untracked movement are rejected`() {
        val guard = LearningSelectionGuard().apply { reset(0, 0) }
        assertFalse(guard.onSelection(0, 0, 0, 4, -1))
        guard.reset(10, 10)
        assertTrue(guard.onSelection(10, 10, 10, 10, -1))
        assertFalse(guard.onSelection(10, 10, 11, 11, -1))
    }

    @Test fun `composing replacements anchor final commit to original region`() {
        val guard = LearningSelectionGuard().apply { reset(10, 10) }
        guard.noteWrite(2, composing = true)
        assertTrue(guard.onSelection(10, 10, 12, 12, 10))
        guard.noteWrite(5, composing = true)
        assertEquals(15, guard.expectedCursor)
        assertTrue(guard.onSelection(12, 12, 15, 15, 10))
        guard.noteWrite(2)
        assertEquals(12, guard.expectedCursor)
        assertTrue(guard.onSelection(15, 15, 12, 12, -1))
    }
}
