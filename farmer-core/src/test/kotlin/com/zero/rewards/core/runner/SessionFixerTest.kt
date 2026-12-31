package com.zero.rewards.core.runner

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFixerTest {
    private val log = mutableListOf<String>()

    private fun fixer(vararg emails: String, results: List<Boolean> = emptyList()): SessionFixer {
        val left = results.toMutableList()
        return SessionFixer("one@x.com", emails.toList()) { log += it; left.removeFirstOrNull() ?: true }
    }

    private fun search(fixer: SessionFixer, vararg gains: Int?): Int? = runBlocking {
        val left = gains.toMutableList()
        testAndFix(fixer::fix) { log += "test"; left.removeAt(0) }
    }

    @Test fun `switches away and back only when nothing was paid`() {
        assertEquals(6, search(fixer("one@x.com", "two@x.com"), 6))
        assertEquals(listOf("test"), log)
        log.clear()
        assertEquals(6, search(fixer("one@x.com", "two@x.com"), 0, 6))
        assertEquals(listOf("test", "two@x.com", "one@x.com", "test"), log)
    }

    @Test fun `an unreadable counter is not a session problem`() {
        assertNull(search(fixer("one@x.com", "two@x.com"), null))
        assertEquals(listOf("test"), log)
    }

    @Test fun `with a single account there is nothing to fix`() {
        assertEquals(0, search(fixer("ONE@x.com", ""), 0))
        assertEquals(listOf("test"), log)
    }

    @Test fun `comes back even if leaving failed, without testing again`() {
        val fixer = fixer("one@x.com", "two@x.com", results = listOf(false, true))
        assertEquals(0, search(fixer, 0))
        assertEquals(listOf("test", "two@x.com", "one@x.com"), log)
        fixer.requireAccount()
    }

    @Test fun `stops the run when it can't come back`() {
        val fixer = fixer("one@x.com", "two@x.com", results = listOf(true, false, false))
        assertThrows(IllegalStateException::class.java) { search(fixer, 0) }
        assertThrows(IllegalStateException::class.java) { fixer.requireAccount() }
    }

    @Test fun `a second try at coming back is enough`() {
        val fixer = fixer("one@x.com", "two@x.com", results = listOf(true, false, true))
        assertTrue(runBlocking { fixer.fix() })
        fixer.requireAccount()
        assertFalse(fixer("one@x.com").canFix)
    }
}
