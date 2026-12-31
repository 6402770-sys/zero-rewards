package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.AutomationNode
import com.zero.rewards.core.automation.TreeNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Structure and wording copied from the 2026-12-22 dumps of the Rewards hub (Bing 34.7). */
class BingHubTest {

    private fun n(depth: Int, text: String? = null, desc: String? = null, id: String? = null, cls: String = "View") = TreeNode(
        AutomationNode(
            handle = 0, text = text, contentDescription = desc, viewId = id, className = "android.widget.$cls",
            packageName = "com.microsoft.bing", boundsL = 0, boundsT = 0, boundsR = 0, boundsB = 0,
            clickable = desc != null, longClickable = false, scrollable = false, focusable = false,
            editable = false, enabled = true, visible = true,
        ),
        depth,
    )

    private fun task(depth: Int, desc: String) = listOf(n(depth, desc = desc), n(depth + 1, desc = desc))

    private fun hub(
        streakClaimed: Boolean = false,
        today: String = "3/120",
        daily: List<String> = listOf(
            "Próximos eventos cerca de mí, Deportes, música y cultura, gana 10\u00A0puntos",
            "¿Sombras de la Stasi?, Pon a prueba tus conocimientos, gana 10\u00A0puntos",
        ),
        activities: List<String> = listOf(
            "Buscar para ganar, Buscar en Bing todos los días para ganar puntos de Rewards, 0 de 60 puntos ganados",
            "Leer para ganar, Leer noticias diariamente para ganar puntos de Rewards, 3 de 30 puntos ganados",
        ),
        activityIds: Boolean = false,
        more: List<String> = listOf("¿Sabes la respuesta?, Comprueba tus conocimientos, gana 5\u00A0puntos"),
    ): List<TreeNode> = listOf(n(18, id = "homePageWrapper"), n(20, "9.606"), n(20, "puntos"), n(20, id = "dailyTaskPanel"),
        n(21, "Rachas"), n(22, "Intervalos diarios", desc = if (streakClaimed) "Intervalos diarios" else null),
        *(if (streakClaimed) emptyArray() else arrayOf(
            n(23, id = "day1"), n(24), n(26, desc = "checked", cls = "Image"), n(23, "Day 1"),
            n(23, id = "day2"), n(24), n(25, "50"), n(23, "Day 2"),
            // The next streak repeats the labels.
            n(22, "Buscar 1 vez"), n(23, id = "other"), n(24), n(23, "Day 1"),
        )),
        // The streak card that shares its title with the daily set.
        n(22, "CONJUNTO DIARIO"), n(22, desc = "CONJUNTO DIARIO"),
        n(21, "Puntos de hoy"), n(22, today), n(21, id = "dailySet"), n(22, "CONJUNTO DIARIO")) +
        daily.flatMap { task(22, it) } +
        listOf(n(21, id = "dailyActivities"), n(22, "Actividades diarias"), n(25, desc = "Click to collapse", cls = "Button")) + activities.flatMapIndexed { i, it ->
            (if (activityIds) listOf(n(22, id = listOf("search", "read")[i])) else emptyList()) + task(23, it)
        } +
        listOf(n(21), n(22, "MÁS ACTIVIDADES", id = "more-activities-panel-title"), n(23, "10/35"), n(22, id = "moreActivities")) +
        more.flatMap { task(23, it) } +
        listOf(n(20), n(21, "Canjea tus puntos", desc = "Canjea tus puntos"))

    private fun withoutIds(tree: List<TreeNode>) = tree.map { it.copy(node = it.node.copy(viewId = null)) }

    private fun checkFresh(state: HubState?) {
        assertNotNull(state)
        state!!
        assertEquals(9606, state.balance)
        assertEquals(HubProgress(3, 120), state.today)
        assertEquals(HubProgress(10, 35), state.moreActivities)
        assertEquals(HubProgress(0, 60), state.search)
        assertEquals(HubProgress(3, 30), state.reading)
        assertFalse(state.searchFinished || state.readingFinished || state.streakClaimed)
        assertEquals(listOf("Próximos eventos cerca de mí" to 10, "¿Sombras de la Stasi?" to 10),
            state.pending(HubSection.DAILY_SET)!!.map { it.name to it.points })
        assertEquals(listOf("¿Sabes la respuesta?" to 5),
            state.pending(HubSection.MORE_ACTIVITIES)!!.map { it.name to it.points })
    }

    @Test fun `reads a fresh day`() = checkFresh(BingHub.read(hub()))

    @Test fun `still reads it when Bing drops every id`() = checkFresh(BingHub.read(withoutIds(hub())))

    @Test fun `finished work reads as finished, not as missing`() {
        for (tree in listOf(hub(true, "120/120", daily = emptyList(), activities = emptyList(), more = emptyList())).flatMap { listOf(it, withoutIds(it)) }) {
            val state = BingHub.read(tree)!!
            assertTrue(state.searchFinished && state.readingFinished && state.streakClaimed)
            assertEquals(emptyList<HubTask>(), state.pending(HubSection.DAILY_SET))
            assertEquals(60, state.gainSince(HubProgress(0, 60), state.search))
        }
    }

    @Test fun `a renamed or reworded activity never passes for finished`() {
        for (desc in listOf("Noticias del día, Lee y suma, 3 de 30 puntos ganados", "Leer para ganar, te faltan 27")) {
            val state = BingHub.read(hub(activities = listOf(desc)))!!
            assertFalse(desc, state.readingFinished)
            assertNull(desc, state.gainSince(HubProgress(0, 60), state.search))
        }
    }

    @Test fun `today's streak coin comes before the checked days`() {
        assertEquals(listOf("day2", "day1"), BingHub.read(hub())!!.streakCoins.map { it.viewId })
        assertEquals(emptyList<AutomationNode>(), BingHub.read(hub(streakClaimed = true))!!.streakCoins)
    }

    /** Portuguese never got a dump: this only swaps the words and keeps the 2026-12-22 structure. */
    @Test fun `with its ids in place the hub reads in an unknown language`() {
        val words = mapOf(
            "puntos" to "pontos", "Puntos de hoy" to "Pontos de hoje", "CONJUNTO DIARIO" to "SÉRIE DIÁRIA",
            "Actividades diarias" to "Atividades diárias", "MÁS ACTIVIDADES" to "MAIS ATIVIDADES",
        )
        val tree = hub(
            daily = listOf("Próximos eventos, Esportes e cultura, ganhe 10\u00A0pontos"),
            more = listOf("Você sabe a resposta?, Teste seus conhecimentos, ganhe 5\u00A0pontos"),
            activities = listOf("Pesquisar para ganhar, 6 de 60 pontos ganhos", "Ler para ganhar, 3 de 30 pontos ganhos"),
            activityIds = true,
        ).map { t -> t.copy(node = t.node.copy(text = words[t.node.text] ?: t.node.text)) }
        val state = BingHub.read(tree)!!
        assertEquals(9606, state.balance)
        assertEquals(HubProgress(3, 120), state.today)
        assertEquals(HubProgress(6, 60), state.search)
        assertEquals(HubProgress(3, 30), state.reading)
        assertEquals(listOf(10), state.pending(HubSection.DAILY_SET)!!.map { it.points })
        assertEquals(listOf(5), state.pending(HubSection.MORE_ACTIVITIES)!!.map { it.points })
    }

    @Test fun `a task without points is still pending`() {
        val state = BingHub.read(hub(daily = listOf("Próximos eventos, Deportes y cultura, reclamá tu premio")))!!
        assertEquals(listOf(0), state.pending(HubSection.DAILY_SET)!!.map { it.points })
    }

    @Test fun `a missing section is unknown, not empty`() {
        val state = BingHub.read(hub().filter { it.node.viewId != "dailySet" && it.node.text != "CONJUNTO DIARIO" })!!
        assertNull(state.pending(HubSection.DAILY_SET))
    }

    @Test fun `other screens are not the hub`() {
        assertNull(BingHub.read(emptyList()))
        // The home header also shows today's points.
        assertNull(BingHub.read(listOf(n(1, id = "compose_home_root"), n(2, "Puntos de hoy"), n(2, "0/60"))))
    }

    @Test fun `counts the searches and articles still missing`() {
        assertEquals(20, HubProgress(0, 60).timesTo())
        assertEquals(1, HubProgress(27, 30).timesTo())
        assertEquals(1, HubProgress(28, 30).timesTo())
        assertEquals(0, HubProgress(60, 60).timesTo())
        // Someone who asked for 5 searches doesn't get 20.
        assertEquals(5, HubProgress(0, 60).timesTo(goal = 15))
        assertEquals(0, HubProgress(18, 60).timesTo(goal = 15))
    }
}
