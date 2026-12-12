package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class IdeasTest {
    @Test
    fun newIdeasAreNumberedAfterTheHighest() {
        assertEquals("Idea 1", IdeaStore.nextName(emptyList()))
        assertEquals("Idea 3", IdeaStore.nextName(listOf("Idea 1", "Blues in E", "Idea 2")))
        assertEquals("Idea 8", IdeaStore.nextName(listOf("Idea 7")))
    }
}
