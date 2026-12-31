package com.zero.rewards.core.runner

import com.zero.rewards.core.account.Account
import com.zero.rewards.core.automation.BingPackage
import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.Label
import com.zero.rewards.core.log.FarmerLog
import com.zero.rewards.core.search.TermPool
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * Bing app search runner.
 *
 * Per query:
 *   1. Ensure Bing app is foregrounded, back to home if necessary
 *   2. Find and tap the search bar
 *   3. Find the focused EditText, type the query
 *   4. Fire IME ACTION_SEARCH (API 30+). Fallback: tap a visible search/submit
 *      button (magnifier icon, "Buscar" contentDesc, etc.)
 *   5. Wait briefly for the results page, back to home
 *
 * Does NOT try to detect results via UI text — Bing's results tabs vary too
 * much. Instead, we check that enough time passed AND the Bing app is still
 * foregrounded.
 *
 * That says nothing about points. After an account switch Bing's browser can stay signed
 * in to the PREVIOUS account while the rest of the app has already moved: on 2026-12-31
 * the 20 searches of one account were paid to the other. It happens now and then, and
 * nothing on screen tells. So the first searches are a test: if this account's counter
 * doesn't move, [fixSession] runs and the test is repeated.
 *
 * @param count searches wanted in the whole run, however many times [run] is called
 * @param fixSession gets Bing's browser onto this account. False when it couldn't be done.
 */
class BingSearchRunner(
    private val primitives: BingPrimitives,
    private val pool: TermPool,
    private val count: Int,
    private val fixSession: suspend () -> Boolean,
) {
    /** Points the counter should reach in this run. Null until the first [run] reads it. */
    private var goal: Int? = null

    /** Searches still missing according to the hub; 0 when that can't be known. */
    internal fun missing(search: HubProgress?): Int = goal?.let { search?.timesTo(it) } ?: 0

    suspend fun run(account: Account): TaskResult {
        if (!primitives.ensureBingForeground()) {
            return TaskResult.Failed("Bing app did not foreground")
        }
        val panel = BingRewardsPanel(primitives)
        val hub = panel.openHub()
        if (hub?.searchFinished == true) return TaskResult.Skipped("search points already complete")
        val before = hub?.search
        if (goal == null && before != null) {
            goal = minOf(before.max, before.done + count * HubProgress.POINTS_EACH)
        }
        val wanted = if (before == null) count else missing(before)
        if (wanted == 0) return TaskResult.Skipped("no searches left to do")

        val minMs = (account.searchDelayMinSec.coerceAtLeast(1)) * 1000L
        val maxMs = (account.searchDelayMaxSec.coerceAtLeast(account.searchDelayMinSec + 1)) * 1000L
        var tried = 0
        var landed = 0
        suspend fun search(times: Int) {
            // Start at the Bing home screen, not on a leftover Cuentas / Rewards / results page.
            primitives.backToBingHome(maxBacks = 5)
            primitives.idle(800, 1_400)
            for (term in pool.take(times)) {
                FarmerLog.d("[${account.label}] search ${++tried} ($wanted wanted) → $term")
                if (performOne(term)) landed++ else FarmerLog.w("[${account.label}] search miss: $term")
                primitives.idle(minMs, maxMs)
            }
        }

        val testSize = minOf(TEST_SEARCHES, wanted)
        val tested = testAndFix(fixSession) {
            val landedBefore = landed
            search(testSize)
            // Nothing landed: that isn't a session problem, and the count below reports it.
            if (landed == landedBefore) null
            else panel.gainSince(before, enough = testSize * HubProgress.POINTS_EACH) { it.search }
                .also { FarmerLog.i("[${account.label}] search: test of $testSize gained ${it ?: '?'}") }
        }
        if (tested == 0) {
            return TaskResult.Failed("Bing isn't counting searches for this account ($landed landed, none paid)")
        }
        val rest = wanted - (tested?.div(HubProgress.POINTS_EACH) ?: testSize)
        if (rest > 0) search(rest)

        if (tried == 0) return TaskResult.Skipped("empty term pool")
        if (landed == 0) return TaskResult.Failed("no searches landed")

        // What Bing actually paid, not an estimate per search.
        val gained = panel.gainSince(before, enough = before?.let { goal?.minus(it.done) }) { it.search }
        FarmerLog.i("[${account.label}] search: $landed/$tried landed, gained ${gained ?: '?'} (was ${before?.done}/${before?.max})")
        return if (gained == 0) TaskResult.Failed("$landed searches landed but Bing paid none")
        else TaskResult.Ok(pointsClaimed = gained ?: 0, detail = "$landed/$tried searches")
    }

    private suspend fun performOne(term: String): Boolean {
        // Step 1: locate the search bar or a search-icon entry point.
        var bar = primitives.findByText(Label.SEARCH_BAR, 4_000L)
        if (bar == null) {
            primitives.scrollUp(0.9f); primitives.idle(600, 1_200)
            bar = primitives.findByText(Label.SEARCH_BAR, 3_000L)
        }
        if (bar == null) {
            FarmerLog.w("search: bar not found — dumping Bing home tree:")
            FarmerLog.d(primitives.host.dumpTree(7))
            return false
        }
        FarmerLog.d("  found search bar: ${bar.describe()}")

        if (!primitives.host.tap(bar)) {
            FarmerLog.w("search: tap on bar failed"); return false
        }
        primitives.idle(900, 1_600)

        // Step 2: find the editable field.
        val editors = primitives.host.findByClass("android.widget.EditText")
        val editor = editors.firstOrNull { it.editable }
            ?: editors.firstOrNull { it.focusable && it.visible }
            ?: editors.firstOrNull()
        if (editor == null) {
            FarmerLog.w("search: no EditText found after tapping bar (dumping tree)")
            FarmerLog.d(primitives.host.dumpTree(6))
            return false
        }
        FarmerLog.d("  found editor: ${editor.describe()}")

        // Clear any existing text, then type.
        primitives.host.setText(editor, "")
        primitives.idle(200, 400)
        if (!primitives.host.setText(editor, term)) {
            FarmerLog.w("search: setText failed")
            return false
        }
        primitives.idle(600, 1_200)

        // Step 3: submit. Try IME enter first (API 30+), then physical taps.
        val imeOk = primitives.host.pressImeAction(editor)
        FarmerLog.d("  imeAction=$imeOk")
        if (!imeOk) {
            if (!trySubmitByUi(term)) {
                FarmerLog.w("search: submit UI not found and IME action failed")
                return false
            }
        }

        // Step 4: wait for results page. We don't need to see specific tabs —
        // just that the Bing app is still foregrounded and some time passed.
        delay(Random.nextLong(3_500L, 6_000L))
        val stillInBing = primitives.host.currentPackage() == BingPackage.PACKAGE
        if (!stillInBing) {
            FarmerLog.w("search: Bing lost foreground after submit")
            return false
        }

        // Step 5: back to home — usually one BACK press returns to the Bing homepage.
        primitives.backToBingHome(maxBacks = 3)
        primitives.idle(800, 1_400)
        return true
    }

    /** Try various physical submit buttons (icon buttons, menu entries). */
    private suspend fun trySubmitByUi(term: String): Boolean {
        // Magnifying-glass icon button near the editor
        val submit = primitives.findByDesc(Label.SEARCH_SUBMIT, 1_500L)
        if (submit != null) {
            primitives.host.tap(submit); return true
        }
        // Tap the first suggestion row that matches our term
        val suggestions = primitives.host.findAllByText(term)
            .filter { it.clickable && it.visible }
        if (suggestions.isNotEmpty()) {
            primitives.host.tap(suggestions.first())
            return true
        }
        return false
    }

    private companion object {
        /** Two, because Bing may not pay a single one that repeats a term. */
        const val TEST_SEARCHES = 2
    }
}

/**
 * Runs [test], and once more if it gained nothing and [fix] could be applied.
 *
 * @return what the last test gained; null when it can't be known, which is not a reason to fix
 */
internal suspend fun testAndFix(fix: suspend () -> Boolean, test: suspend () -> Int?): Int? {
    val gained = test()
    return if (gained == 0 && fix()) test() else gained
}
