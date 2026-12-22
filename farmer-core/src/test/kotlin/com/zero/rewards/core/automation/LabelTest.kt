package com.zero.rewards.core.automation

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class LabelTest {

    @After fun reset() { Label.applyAdditions("{}") }

    private val otherTitle = """{"add": {"more_activities_title": ["Otras actividades"], "from_a_newer_app": ["x y"]}}"""

    @Test fun `matches ignore case and no-break spaces`() {
        assertTrue("MÁS\u00A0ACTIVIDADES " in Label.MORE_ACTIVITIES_TITLE)
        assertFalse("Más actividades de hoy" in Label.MORE_ACTIVITIES_TITLE)
        assertFalse(null in Label.MORE_ACTIVITIES_TITLE)
    }

    @Test fun `additions go first and never remove the built-in values`() {
        assertEquals(1, Label.applyAdditions(otherTitle))
        assertEquals(listOf("Otras actividades", "Más actividades", "More activities"), Label.MORE_ACTIVITIES_TITLE.all)
        assertTrue("otras actividades" in Label.MORE_ACTIVITIES_TITLE)
        // Dropping it from the file drops it from the app.
        Label.applyAdditions("""{"add": {}}""")
        assertFalse("otras actividades" in Label.MORE_ACTIVITIES_TITLE)
    }

    @Test fun `a bad file changes nothing`() {
        Label.applyAdditions(otherTitle)
        val bad = listOf(
            "<html>404</html>", "[]", """{"add": {"home_tab": "Inicio"}}""", """{"add": {"home_tab": ["Principal", "a"]}}""",
            """{"add": {"home_tab": ["${"x".repeat(81)}"]}}""", """{"add": {"home_tab": [${(1..21).joinToString { "\"v$it\"" }}]}}""",
        )
        for (json in bad) assertThrows(json, Exception::class.java) { Label.applyAdditions(json) }
        assertEquals(listOf("Inicio", "Home"), Label.HOME_TAB.all)
        assertTrue("otras actividades" in Label.MORE_ACTIVITIES_TITLE)
    }

    @Test fun `the published file is valid and only names labels that exist`() {
        val json = File("../bing-labels.json").readText()
        Label.applyAdditions(json)
        val keys = Json.parseToJsonElement(json).jsonObject["add"]!!.jsonObject.keys
        assertEquals(emptySet<String>(), keys - Label.entries.map { it.key }.toSet())
    }

    @Test fun `downloads, then lives off the saved copy`() = runBlocking {
        val cache = File.createTempFile("labels", ".json").apply { delete(); deleteOnExit() }
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/bing-labels.json"
        thread(isDaemon = true) {
            for (status in listOf("404 Not Found", "200 OK")) server.accept().use { socket ->
                val request = socket.getInputStream().bufferedReader()
                while (!request.readLine().isNullOrEmpty()) Unit
                socket.getOutputStream().write(
                    "HTTP/1.1 $status\r\nContent-Length: ${otherTitle.length}\r\nConnection: close\r\n\r\n$otherTitle".toByteArray(),
                )
            }
            server.close()
        }
        assertEquals("built-in only (HTTP 404)", LabelUpdates.refresh(cache, url))
        assertEquals("downloaded, 1 added", LabelUpdates.refresh(cache, url))
        server.close()
        Label.applyAdditions("{}")
        assertTrue(LabelUpdates.refresh(cache, url).startsWith("saved copy, 1 added"))
        assertTrue("otras actividades" in Label.MORE_ACTIVITIES_TITLE)
    }
}
