package com.zero.rewards.core.runner

import com.zero.rewards.core.account.Account
import com.zero.rewards.core.automation.AutomationNode
import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.FrameMotion
import com.zero.rewards.core.log.FarmerLog

/**
 * Leer para ganar / Read to earn runner.
 *
 * Entry flow (per operator spec):
 *   1. Go to Bing Inicio (the home tab).
 *   2. Scroll down a few viewport fractions — the news feed (cards under
 *      the glance row) starts below the search bar.
 *   3. In the feed, pick cards that are neither ads nor videos. Tap each.
 *   4. Dwell 3-3.5 s inside the article — enough for the read credit.
 *   5. Back → scroll past the just-read article → next.
 *
 * Cap: 10 articles × 3 pts = 30 pts per day (Microsoft Rewards daily cap).
 *
 * The feed structure and the ad / video signals live in [BingFeed]. A card marked as a
 * video is always skipped; motion in the image ([looksLikePlayingVideo]) only catches
 * the ones that aren't marked.
 */
class BingReadToEarnRunner(
    private val primitives: BingPrimitives,
    private val targetArticles: Int = 10,
) {

    /**
     * Structure dump mode (HANDOFF REGLA CERO) — replaces the farm while
     * [StructureDumpMode.READ_TO_EARN] is on. Goes to Inicio, dumps it, scrolls
     * down in 6 calibrated 0.7 steps dumping at each stop together with what
     * the feed selector finds there, then taps ONE non-ad article (tapCoord on
     * its title), dumps the article screen, presses BACK and dumps again. A
     * final 60 s watch lets the operator wander by hand (e.g. the Rewards hub).
     */
    private suspend fun dumpStructure(account: Account): TaskResult {
        val dump = BingStructureDump(primitives.host)
        if (!primitives.ensureBingForeground()) return TaskResult.Skipped("Bing not foreground")
        if (!primitives.backToBingHome()) return TaskResult.Skipped("Bing Inicio not reachable")
        primitives.idle(800, 1_200)

        dump.snapshot("R2E/INICIO_TOP")
        probeFeed("INICIO_TOP")
        for (step in 1..6) {
            primitives.scrollDown(0.7f); primitives.idle(700, 1_000)
            dump.snapshot("R2E/SCROLL_$step")
            probeFeed("SCROLL_$step")
        }

        val target = findFeedCards().firstOrNull { !it.isAd && !it.isVideo }
        if (target == null) {
            FarmerLog.w("[${account.label}] R2E DUMP: no non-ad card in the tappable band at SCROLL_6 — article not dumped")
        } else {
            FarmerLog.i("[${account.label}] R2E DUMP: tapCoord on '${target.desc.take(60)}' ${target.card.describe()}")
            val (x, y) = titlePoint(target)
            primitives.host.tapCoord(x, y)
            primitives.idle(4_000, 4_800)
            dump.snapshot("R2E/ARTICLE")
            FarmerLog.d("R2E DUMP: after tap screen=${screen()} pkg=${primitives.host.currentPackage()}")
            primitives.host.back()
            primitives.idle(1_500, 2_200)
            dump.snapshot("R2E/AFTER_BACK")
            probeFeed("AFTER_BACK")
        }

        FarmerLog.i("[${account.label}] R2E DUMP: 60 s free watch — optionally open the Rewards hub and its 'Leer para ganar' entry by hand")
        dump.watch("R2E", durationMs = 60_000L)

        primitives.backToBingHome()
        return TaskResult.Skipped("structure dump mode — see R2E DUMP log")
    }

    /** Read-only: what the feed selector finds at the current scroll position. */
    private suspend fun probeFeed(where: String) {
        val cards = findFeedCards()
        FarmerLog.d("FEED PROBE @$where: cards=${cards.size} screen=${screen()}")
        for (c in cards) {
            FarmerLog.d("  card y=${c.card.boundsT}..${c.card.boundsB} ad=${c.adSignals} video=${c.isVideo} desc='${c.desc.take(60)}'")
        }
    }

    /**
     * Diagnostic (replaces the farm while [StructureDumpMode.READ_TO_EARN_VIDEO_HUNT]
     * is on). Sweeps up to 14 feed positions, logs EVERY card once with its ad
     * signals, snapshots the screen when the missing 'Más' menu is the only ad
     * signal, and opens up to 2 "Video:" cards to dump what the player screen is.
     */
    private suspend fun videoHunt(account: Account): TaskResult {
        val dump = BingStructureDump(primitives.host)
        if (!primitives.ensureBingForeground()) return TaskResult.Skipped("Bing not foreground")
        if (!primitives.backToBingHome()) return TaskResult.Skipped("Bing Inicio not reachable")
        primitives.idle(800, 1_200)
        FarmerLog.i("[${account.label}] VIDEO HUNT: sweeping the feed — every card is logged with its signals")
        repeat(3) { primitives.scrollDown(0.7f); primitives.idle(450, 750) }

        val seen = mutableSetOf<String>()
        var opened = 0
        var anomalySnapshots = 0
        for (step in 1..14) {
            val cards = findFeedCards()
            var candidate: FeedCard? = null
            var anomaly = false
            for (c in cards) {
                if (!seen.add(c.key)) continue
                FarmerLog.d("HUNT step=$step card y=${c.card.boundsT}..${c.card.boundsB} adSignals=${c.adSignals} video=${c.isVideo} desc='${c.desc.take(70)}'")
                if (candidate == null && c.isVideo && !c.isAd && opened < 2) candidate = c
                if (c.adSignals == listOf("noMenu")) anomaly = true
            }
            if (anomaly && anomalySnapshots < 3) {
                anomalySnapshots++
                dump.snapshot("HUNT/NO_MENU_step$step")
            }
            if (candidate != null) {
                opened++
                dump.snapshot("HUNT/VIDEO_CARD_FEED_step$step")
                FarmerLog.i("[${account.label}] VIDEO HUNT: tapCoord on '${candidate.desc.take(60)}' ${candidate.card.describe()}")
                val (x, y) = titlePoint(candidate)
                primitives.host.tapCoord(x, y)
                primitives.idle(4_000, 4_800)
                dump.snapshot("HUNT/VIDEO_ARTICLE_$opened")
                FarmerLog.d("HUNT: after tap screen=${screen()}")
                primitives.host.back()
                primitives.idle(1_500, 2_200)
            }
            primitives.scrollDown(0.7f); primitives.idle(700, 1_000)
        }
        FarmerLog.i("[${account.label}] VIDEO HUNT: done — cards seen=${seen.size} videoOpened=$opened noMenuSnapshots=$anomalySnapshots")
        primitives.backToBingHome()
        return TaskResult.Skipped("structure dump mode — see VIDEO HUNT log")
    }

    suspend fun run(account: Account): TaskResult {
        if (StructureDumpMode.READ_TO_EARN) return dumpStructure(account)
        if (StructureDumpMode.READ_TO_EARN_VIDEO_HUNT) return videoHunt(account)

        // Ask the hub how much is left: 3 points per article.
        val panel = BingRewardsPanel(primitives)
        val hub = panel.openHub()
        if (hub?.readingFinished == true) return TaskResult.Skipped("reading points already complete")
        val before = hub?.reading
        val target = before?.let { minOf(targetArticles, it.timesTo()) } ?: targetArticles

        // Reach Inicio. backToBingHome handles the "already there / tap
        // Inicio tab / relaunch" cascade internally.
        if (!primitives.backToBingHome()) {
            FarmerLog.w("[${account.label}] read-to-earn: Inicio didn't come up")
            return TaskResult.Skipped("Bing Inicio not reachable")
        }
        primitives.idle(600, 1_000)

        // Scroll down into the feed. Three viewport chunks is enough on
        // every Bing build we've seen — the "Para Ti" strip starts ~1.5
        // viewports below the Copilot search bar.
        FarmerLog.d("[${account.label}] read-to-earn: on Inicio, scrolling into feed")
        repeat(3) { primitives.scrollDown(0.7f); primitives.idle(450, 750) }

        // Verify feed is actually visible. If not, scroll a few more times
        // before giving up — some builds push the strip further down after
        // a "glance" carousel or a promo card.
        if (findFeedCards().isEmpty()) {
            FarmerLog.d("[${account.label}] read-to-earn: no feed cards yet, scrolling further")
            repeat(3) { primitives.scrollDown(0.7f); primitives.idle(450, 750) }
            if (findFeedCards().isEmpty()) {
                FarmerLog.w("[${account.label}] read-to-earn: feed not visible on Inicio")
                primitives.backToBingHome()
                return TaskResult.Failed("feed not visible on Inicio")
            }
        }

        val visitedKeys = mutableSetOf<String>()
        var read = 0
        var skippedAds = 0
        var skippedVideos = 0
        var staleRounds = 0
        val maxIters = 80

        for (iter in 0 until maxIters) {
            if (read >= target) {
                FarmerLog.d("[${account.label}] read-to-earn: hit target $target articles")
                break
            }
            if (staleRounds >= 5) {
                FarmerLog.d("[${account.label}] read-to-earn: $staleRounds stale rounds, stop")
                break
            }

            val cards = findFeedCards()
            val next = cards.firstOrNull { it.key !in visitedKeys }

            if (next == null) {
                // Off the feed (article that didn't close, ad browser, launcher):
                // scrolling there would never find a card.
                if (cards.isEmpty() && screen() != FeedScreen.FEED && !returnToFeed()) {
                    FarmerLog.w("[${account.label}] read-to-earn: lost the feed and couldn't get back, stop")
                    break
                }
                staleRounds++
                FarmerLog.d("[${account.label}] read-to-earn iter $iter: no new cards (stale #$staleRounds), scroll down")
                primitives.scrollDown(0.65f); primitives.idle(500, 900)
                continue
            }
            staleRounds = 0
            visitedKeys += next.key

            when {
                next.isAd -> {
                    FarmerLog.d("[${account.label}] skip AD ${next.adSignals}: '${next.desc.take(50)}'")
                    skippedAds++
                    primitives.scrollDown(0.4f); primitives.idle(300, 500)
                }
                next.isVideo -> {
                    FarmerLog.d("[${account.label}] skip VIDEO (marked): '${next.desc.take(50)}'")
                    skippedVideos++
                    primitives.scrollDown(0.4f); primitives.idle(300, 500)
                }
                else -> {
                    // Videos may autoplay (muted) about a second after entering view and
                    // hide the play icon, so an unmarked card is also checked for motion.
                    primitives.idle(900, 1_200)
                    // The feed may still have been moving when the card was found, so
                    // never act on those bounds: re-read them once it stands still.
                    val card = settledCard(next.key)
                    if (card == null) {
                        FarmerLog.d("[${account.label}] card moved out of view before the tap: '${next.desc.take(50)}'")
                        continue
                    }
                    if (card.isVideo || looksLikePlayingVideo(card) == true) {
                        FarmerLog.d("[${account.label}] skip VIDEO (${if (card.isVideo) "marked" else "motion"}): '${next.desc.take(50)}'")
                        skippedVideos++
                        primitives.scrollDown(0.4f); primitives.idle(300, 500)
                        continue
                    }
                    FarmerLog.i("[${account.label}] read #${read + 1}/$target (attempt): '${next.desc.take(60)}'")
                    val navigated = tapUntilOpen(card)
                    if (!navigated) {
                        FarmerLog.w("[${account.label}] tap on '${next.desc.take(30)}' failed to open after retries — skip, not counted")
                        returnToFeed()
                        primitives.scrollDown(0.4f); primitives.idle(300, 500)
                        continue
                    }

                    // Per operator: 3-3.5 s inside the article is enough for
                    // Bing to credit the read. No scrolling, no pretending.
                    primitives.idle(3_000, 3_500)
                    read++
                    FarmerLog.i("[${account.label}] read #$read/$target DONE")

                    returnToFeed()

                    // Scroll past the just-read card so the next iter starts
                    // on fresh viewport content.
                    primitives.scrollDown(0.55f); primitives.idle(300, 500)
                }
            }
        }

        FarmerLog.i("[${account.label}] read-to-earn: read=$read ads=$skippedAds videos=$skippedVideos target=$target")
        if (read == 0) return TaskResult.Failed("no articles read")

        // What Bing actually paid.
        val gained = panel.gainSince(before) { it.reading }
        FarmerLog.i("[${account.label}] read-to-earn: gained ${gained ?: '?'} (was ${before?.done}/${before?.max})")
        return if (gained == 0) TaskResult.Failed("$read articles read but Bing paid none")
        else TaskResult.Ok(
            pointsClaimed = gained ?: 0,
            detail = "$read articles, $skippedAds ads, $skippedVideos videos skipped",
        )
    }

    private companion object {
        /** Share of sampled image pixels that must change between two frames to call it a playing video. */
        const val VIDEO_MOTION_MIN = 0.01

        /** Above this share of changed pixels in the (static) headline, the feed itself is moving. */
        const val VIDEO_CONTROL_MAX = 0.005
    }

    /** One accessibility snapshot, visible non-empty nodes only. */
    private suspend fun snapshotVisible(): List<AutomationNode> =
        primitives.host.snapshotTree(DumpFormat.FETCH_DEPTH)
            .map { it.node }
            .filter { it.visible && it.width > 0 && it.height > 0 }

    private suspend fun findFeedCards(): List<FeedCard> =
        BingFeed.cards(snapshotVisible(), primitives.host.screenWidth, primitives.host.screenHeight)

    private suspend fun screen(): FeedScreen = BingFeed.screen(snapshotVisible())

    /** The card with [key] once two snapshots in a row agree on its position; null if it left the view. */
    private suspend fun settledCard(key: String): FeedCard? {
        var prev = findFeedCards().firstOrNull { it.key == key }
        repeat(6) {
            primitives.idle(250, 350)
            val cur = findFeedCards().firstOrNull { it.key == key }
            if (cur != null && cur.card.boundsT == prev?.card?.boundsT) return cur
            prev = cur
        }
        return null
    }

    private fun titlePoint(c: FeedCard): Pair<Float, Float> {
        val y = c.title?.centerY ?: (c.card.boundsB - c.card.height * 17 / 100)
        return c.card.centerX.toFloat() to y.toFloat()
    }

    private fun imagePoint(c: FeedCard): Pair<Float, Float> =
        c.card.centerX.toFloat() to (c.card.boundsT + c.card.height / 3).toFloat()

    /**
     * Open the article: tap the headline, then the image, then the headline again,
     * because Bing sometimes swallows a gesture. The card's position is re-read
     * before every retry. True only when the article screen is actually up.
     */
    private suspend fun tapUntilOpen(card: FeedCard): Boolean {
        var current = card
        for ((attempt, label) in listOf("title", "image", "title").withIndex()) {
            if (attempt > 0) current = settledCard(card.key) ?: return false
            val (x, y) = if (label == "image") imagePoint(current) else titlePoint(current)
            FarmerLog.d("  tap try #${attempt + 1} '$label' ($x, $y) for '${card.desc.take(30)}'")
            primitives.host.tapCoord(x, y)
            when (waitArticle(5_000L)) {
                FeedScreen.ARTICLE -> return true
                FeedScreen.FEED -> FarmerLog.d("  tap '$label' didn't navigate (still on feed) — retry")
                FeedScreen.UNKNOWN -> {
                    FarmerLog.w("  tap '$label' left the feed for an unknown screen")
                    return false
                }
            }
        }
        return false
    }

    /**
     * Poll until an article is up, or [timeoutMs]. Returns the last screen seen:
     * an empty tree is UNKNOWN, never "opened" (it shows up mid-transition).
     */
    private suspend fun waitArticle(timeoutMs: Long): FeedScreen {
        val deadline = System.currentTimeMillis() + timeoutMs
        primitives.idle(600, 900)
        var last = screen()
        while (last != FeedScreen.ARTICLE && System.currentTimeMillis() < deadline) {
            primitives.idle(300, 450)
            last = screen()
        }
        return last
    }

    /**
     * Back to the feed. BACK is only pressed while an article is confirmed on
     * screen: pressed on Inicio it closes Bing. Anything else goes through
     * [BingPrimitives.backToBingHome], which relaunches Bing if needed.
     */
    private suspend fun returnToFeed(): Boolean {
        repeat(4) {
            when (screen()) {
                FeedScreen.FEED -> return true
                FeedScreen.ARTICLE -> { primitives.host.back(); primitives.idle(800, 1_300) }
                FeedScreen.UNKNOWN -> primitives.idle(600, 900)
            }
        }
        if (screen() == FeedScreen.FEED) return true
        FarmerLog.w("  not back on the feed — going through Inicio")
        primitives.backToBingHome()
        primitives.idle(600, 900)
        return screen() == FeedScreen.FEED
    }

    /**
     * Motion test for an auto-playing feed video. Compares the card's image between
     * screenshots ~0.5 s apart. Still images change 0.00 % of the sampled pixels;
     * playing videos 6–96 % (2026-11-21 captures). The headline is a control: if it
     * changes too, the feed is still scrolling and that pair is ignored.
     *
     * Returns true = playing video, false = static, null = can't tell (no screenshot
     * support/capability, or still scrolling).
     */
    private suspend fun looksLikePlayingVideo(card: FeedCard): Boolean? {
        val c = card.card
        // Image: 920x445 starting 30 px into a 980 px wide card.
        val left = c.boundsL + c.width * 4 / 100
        val right = c.boundsR - c.width * 4 / 100
        val imgTop = c.boundsT + c.width * 4 / 100
        val imgBot = c.boundsT + c.width * 47 / 100
        val ctrlTop = card.title?.boundsT ?: (c.boundsB - c.height * 24 / 100)
        val ctrlBot = card.title?.boundsB ?: (c.boundsB - c.height * 10 / 100)

        var prev = primitives.host.captureScreen() ?: run {
            FarmerLog.w("  videoCheck: no screenshot (API < 30, capability missing or refused) — going by the card's marks only")
            return null
        }
        // Two clean pairs (headline still) decide "static". A pair where the headline
        // moved means the feed is still scrolling, so keep comparing — up to 4 pairs —
        // instead of giving up with "unknown".
        var stablePairs = 0
        repeat(4) {
            primitives.idle(500, 600)
            val cur = primitives.host.captureScreen() ?: return null
            val img = FrameMotion.changedFraction(prev, cur, left, imgTop, right, imgBot) ?: return null
            val ctrl = FrameMotion.changedFraction(prev, cur, left, ctrlTop, right, ctrlBot) ?: 0.0
            FarmerLog.d("  videoCheck: image changed ${"%.1f".format(img * 100)}%, headline ${"%.1f".format(ctrl * 100)}%")
            if (ctrl <= VIDEO_CONTROL_MAX) {
                if (img >= VIDEO_MOTION_MIN) return true
                if (++stablePairs >= 2) return false
            }
            prev = cur
        }
        return if (stablePairs >= 1) false else null
    }
}
