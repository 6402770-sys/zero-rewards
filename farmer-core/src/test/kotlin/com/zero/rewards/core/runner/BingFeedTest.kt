package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.AutomationNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Geometry and labels copied from the 2026-12-22 dump of Bing 34.7 (1080x2340 app area). */
class BingFeedTest {

    private fun node(
        x: Int, y: Int, w: Int, h: Int,
        text: String? = null, desc: String? = null, id: String? = null, click: Boolean = false,
    ) = AutomationNode(
        handle = 0, text = text, contentDescription = desc, viewId = id, className = "android.view.View",
        packageName = "com.microsoft.bing", boundsL = x, boundsT = y, boundsR = x + w, boundsB = y + h,
        clickable = click, longClickable = false, scrollable = false, focusable = false,
        editable = false, enabled = true, visible = true,
    )

    private val chrome = listOf(
        node(0, 0, 1080, 2340, id = "compose_home_root"),
        node(63, 2200, 140, 140, desc = "Inicio"),
        node(267, 2200, 140, 140, click = true),
        node(267, 2200, 140, 140, desc = "Cámara"),
    )

    private fun article(y: Int, title: String, h: Int = 778) = listOf(
        node(50, y, 980, h, click = true),
        node(50, y, 980, h, desc = "$title. A24.com, · 27d"),
        node(80, y + 30, 920, 445, desc = title),
        node(845, y + 50, 120, 120, click = true),
        node(845, y + 50, 120, 120, desc = "Más"),
        node(160, y + 505, 810, 60, text = "A24.com · 27d"),
        node(110, y + 585, 860, h - 660, text = title),
    )

    private fun ad(y: Int) = listOf(
        node(50, y, 980, 713, click = true),
        node(50, y, 980, 713, desc = "Hacé tu guita ahora con 100 giros gratis. Anuncio, Juegos que pagan"),
        node(110, y + 475, 120, 110, click = true),
        node(110, y + 515, 119, 40, desc = "Privacidad de los anuncios"),
        node(120, y + 519, 99, 33, text = "Anuncio"),
        node(110, y + 585, 860, 53, text = "Hacé tu guita ahora con 100 giros gratis"),
    )

    /** Copied from the 2026-12-31 dump: a video that was NOT autoplaying. */
    private fun video(y: Int, descTail: String = ". Reproducir vídeo", icon: String? = "Reproducir vídeo", length: String? = "0:11") = listOf(
        node(50, y, 980, 778, click = true),
        node(50, y, 980, 778, desc = "Postre de chocolate saludable listo en minutos. Dip House, · 2m$descTail"),
        node(80, y + 30, 920, 445, desc = "Postre de chocolate saludable listo en minutos"),
        node(480, y + 193, 120, 120, desc = icon),
        node(115, y + 390, 64, 60, text = length),
        node(845, y + 50, 120, 120, click = true),
        node(845, y + 50, 120, 120, desc = "Más"),
        node(160, y + 505, 810, 60, text = "Dip House · 2m"),
        node(110, y + 585, 860, 118, text = "Postre de chocolate saludable listo en minutos"),
    )

    private fun cards(nodes: List<AutomationNode>) = BingFeed.cards(nodes, 1080, 2340)

    @Test fun `finds articles and flags the ad between them`() {
        val found = cards(chrome + article(120, "Pan dulce casero: la receta") + ad(928) )
        assertEquals(2, found.size)
        assertFalse(found[0].isAd)
        assertEquals("Pan dulce casero: la receta", found[0].title?.text)
        assertEquals(listOf("desc", "chip", "privacy", "noMenu"), found[1].adSignals)
    }

    @Test fun `ignores cards cut by the top edge or covered by the bottom nav`() {
        val cutTop = listOf(node(50, 0, 980, 726, click = true), node(50, 0, 980, 726, desc = "Título cortado. A24.com"))
        assertTrue(cards(chrome + cutTop + article(1564, "Queda debajo de la barra", 776)).isEmpty())
    }

    @Test fun `a still video card is a video and the article below it is not`() {
        val found = cards(chrome + video(337) + article(1145, "Echar vinagre a las papas fritas: para qué sirve"))
        assertEquals(listOf(true, false), found.map { it.isVideo })
        assertFalse(found[0].isAd)
    }

    @Test fun `any one of the video marks is enough`() {
        assertTrue(cards(chrome + video(337, icon = null, length = null)).single().isVideo)
        assertTrue(cards(chrome + video(337, descTail = "", length = null)).single().isVideo)
        assertTrue(cards(chrome + video(337, descTail = "", icon = null)).single().isVideo)
        assertTrue(cards(chrome + video(337, descTail = "", icon = null, length = "1:02:33")).single().isVideo)
        assertFalse(cards(chrome + video(337, descTail = "", icon = null, length = null)).single().isVideo)
    }

    @Test fun `news about ads is not an ad`() {
        val found = cards(chrome + article(500, "El anuncio de Milei que sorprendió a todos"))
        assertFalse(found.single().isAd)
    }

    @Test fun `key ignores the source and age suffix`() {
        val title = "Dibu Martínez la pasó mal ante Aston Villa"
        val withAge = cards(chrome + article(500, title)).single()
        val withoutAge = withAge.copy(desc = "$title. 442")
        assertEquals(withAge.key, withoutAge.key)
    }

    @Test fun `card without any label is skipped`() {
        assertNull(cards(chrome + node(50, 500, 980, 778, click = true)).firstOrNull())
    }

    @Test fun `an empty tree is not an open article`() {
        assertEquals(FeedScreen.UNKNOWN, BingFeed.screen(emptyList()))
        assertEquals(FeedScreen.FEED, BingFeed.screen(chrome))
        assertEquals(FeedScreen.ARTICLE, BingFeed.screen(listOf(node(20, 130, 90, 90, desc = "Atrás", click = true))))
    }
}
