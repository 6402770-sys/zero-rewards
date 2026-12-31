package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.AutomationNode
import com.zero.rewards.core.automation.Label

/** One news card of the Inicio feed, fully inside the tappable band. */
internal data class FeedCard(
    /** The whole card: this is the node Bing makes clickable. */
    val card: AutomationNode,
    /** Headline TextView at the bottom of the card. */
    val title: AutomationNode?,
    val desc: String,
    /** Names of the ad signals that fired; empty = not an ad. */
    val adSignals: List<String>,
    val isVideo: Boolean,
) {
    val isAd: Boolean get() = adSignals.isNotEmpty()

    /**
     * Stable dedup key. The desc is "headline. source, · 5h" and the age changes
     * between passes, so only the headline (before the first ". ") counts. Heads
     * under 15 chars fall back to the full desc so unrelated cards never collide.
     */
    val key: String
        get() {
            val head = desc.split(". ").first().trim()
            return (if (head.length >= 15) head else desc).take(40).lowercase()
        }
}

/** What a snapshot shows. [UNKNOWN] includes the empty tree seen mid-transition. */
internal enum class FeedScreen { FEED, ARTICLE, UNKNOWN }

/**
 * Pure reading of the Inicio news feed from an accessibility snapshot.
 *
 * Structure from the 2026-12-22 dump (Bing 34.7, 1080 px wide). The feed is
 * native Compose now, no longer a WebView:
 *   - Card: clickable `View` 980x713 (one-line headline) or 980x778 (two lines)
 *     at x=50. A child `View` with the SAME bounds carries the desc:
 *     "headline. source, · 5h", or "headline. Anuncio, advertiser" for ads.
 *   - Inside: image 920x445 at the top, source row, headline TextView (x=110).
 *   - Articles have a clickable 120x120 'Más' in the top-right corner. Ads don't;
 *     they have an 'Anuncio' chip and a 'Privacidad de los anuncios' button.
 *   - Videos (2026-12-31 dump) add ". Reproducir vídeo" to the desc, a 120x120 node with
 *     that same desc over the image, and the length ("0:11") in a TextView. They may
 *     autoplay or just sit there, so a still image doesn't rule a video out.
 *   - Cards cut by the top edge or running under the bottom nav (y=2199) report
 *     clipped or covered bounds, so only fully visible ones are returned.
 *   - Inicio's root has the test tag `compose_home_root` at any scroll position.
 *     The sticky 'Buscar' header is gone. An article is another activity with an
 *     'Atrás' button.
 */
internal object BingFeed {
    /** Length badge of a video: "0:11", "1:02:33". */
    private val DURATION = Regex("""^(\d{1,2}:)?\d{1,2}:\d{2}$""")

    fun screen(nodes: List<AutomationNode>): FeedScreen = when {
        nodes.any { it.viewId?.substringAfterLast('/') in Label.HOME_ROOT_ID } -> FeedScreen.FEED
        nodes.any { it.clickable && it.contentDescription in Label.BACK_BUTTON } -> FeedScreen.ARTICLE
        else -> FeedScreen.UNKNOWN
    }

    /** Fully visible cards, top to bottom. Sizes are relative to the screen width. */
    fun cards(nodes: List<AutomationNode>, screenW: Int, screenH: Int): List<FeedCard> {
        val top = (screenH * 0.04).toInt()
        val bottom = nodes
            .filter { it.boundsT > screenH * 0.8 && it.contentDescription in Label.BOTTOM_BAR }
            .minOfOrNull { it.boundsT }
            ?: (screenH * 0.89).toInt()

        return nodes.filter { n ->
            n.clickable &&
                n.boundsL <= screenW * 0.08 &&
                n.width >= screenW * 0.85 &&
                n.height >= screenW * 0.5 && n.height <= screenW &&
                n.boundsT >= top && n.boundsB <= bottom
        }.sortedBy { it.boundsT }.mapNotNull { toCard(it, nodes) }
    }

    private fun toCard(card: AutomationNode, nodes: List<AutomationNode>): FeedCard? {
        val inside = nodes.filter { n ->
            n !== card && n.boundsL >= card.boundsL && n.boundsR <= card.boundsR &&
                n.boundsT >= card.boundsT && n.boundsB <= card.boundsB
        }
        val title = inside
            .filter { !it.text.isNullOrBlank() && it.width >= card.width * 0.7 && it.centerY > card.centerY }
            .maxByOrNull { it.boundsT }
        val desc = card.contentDescription?.takeIf { it.isNotBlank() }
            ?: inside.firstOrNull {
                it.boundsT == card.boundsT && it.boundsB == card.boundsB && !it.contentDescription.isNullOrBlank()
            }?.contentDescription
            ?: title?.text
            ?: return null

        return FeedCard(card, title, desc.trim(), adSignals(card, desc, inside), isVideo(desc, inside))
    }

    private fun adSignals(card: AutomationNode, desc: String, inside: List<AutomationNode>): List<String> = buildList {
        // The label in the desc tail. A plain word match would skip news about "un anuncio".
        if (Label.AD_CHIP.all.any { desc.contains(". $it, ") }) add("desc")
        if (inside.any { it.text in Label.AD_CHIP || it.contentDescription in Label.AD_CHIP }) add("chip")
        if (inside.any { Label.AD_PRIVACY.isPartOf(it.contentDescription) }) add("privacy")
        val hasMenu = inside.any { n ->
            n.clickable && n.width < card.width * 0.3 &&
                n.centerX > card.boundsL + card.width * 0.75 &&
                n.centerY < card.boundsT + card.height * 0.25
        }
        if (!hasMenu) add("noMenu")
    }

    private fun isVideo(desc: String, inside: List<AutomationNode>): Boolean {
        val words = Label.VIDEO_WORD.all.joinToString("|") { Regex.escape(it) }
        val word = Regex("\\b($words)\\b", RegexOption.IGNORE_CASE)
        return word.containsMatchIn(desc) || inside.any {
            word.containsMatchIn(it.contentDescription.orEmpty()) || DURATION.matches(it.text?.trim().orEmpty())
        }
    }
}
