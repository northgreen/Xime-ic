package com.kingzcheung.xime.service

import org.junit.Assert.*
import org.junit.Test

class SchemaRequestEpochTest {
    @Test fun `restart coalescing preserves pending initial ascii decision`() {
        val epochs = SchemaRequestEpoch()
        epochs.newRestore(restarting = false)
        val restart = epochs.newRestore(restarting = true)
        assertTrue(restart.initializeAscii)
        epochs.didRestore(restart)
        assertFalse(epochs.newRestore(restarting = true).initializeAscii)
    }
    @Test fun `focus restores coalesce and cannot supersede an explicit user selection`() {
        val epochs = SchemaRequestEpoch()
        val firstFocus = epochs.newRestore()
        val nextFocus = epochs.newRestore()
        assertFalse(epochs.isCurrent(firstFocus))
        assertTrue(epochs.isCurrent(nextFocus))
        val selected = epochs.newSwitch()
        assertFalse(epochs.isCurrent(nextFocus))
        val newFocus = epochs.newRestore()
        assertTrue(epochs.isCurrent(selected))
        assertTrue(epochs.isCurrent(newFocus))
        val newerChoice = epochs.newSwitch()
        assertFalse(epochs.isCurrent(selected))
        assertFalse(epochs.isCurrent(newFocus))
        assertTrue(epochs.isCurrent(newerChoice))
    }
}
