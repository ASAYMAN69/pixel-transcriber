package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelHolderTest {
    @Test
    fun `creates the resource lazily on first use`() {
        var created = 0
        var released = 0
        val holder = ModelHolder<String> { released++ }

        assertEquals(0, created)
        assertEquals(0, released)
        val first = holder.getOrCreate { created++; "value" }
        assertEquals(1, created)
        assertEquals(0, released)
        assertSame(first, holder.getOrCreate { created++; "other" })
        assertEquals(1, created)
        assertEquals(0, released)
    }

    @Test
    fun `release frees the resource and is safe to call twice`() {
        var released = 0
        val holder = ModelHolder<String> { released++ }

        holder.getOrCreate { "value" }
        assertTrue(holder.isLoaded)

        holder.release()
        assertFalse(holder.isLoaded)
        assertEquals(1, released)

        holder.release()
        assertEquals(1, released)
    }

    @Test
    fun `a new holder after release creates a fresh resource`() {
        var released = 0
        val holder = ModelHolder<String> { released++ }

        holder.getOrCreate { "first" }
        holder.release()
        val second = holder.getOrCreate { "second" }

        assertEquals("second", second)
        assertEquals(1, released)
    }
}