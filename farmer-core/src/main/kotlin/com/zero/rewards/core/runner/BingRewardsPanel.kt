package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.Label
import com.zero.rewards.core.log.FarmerLog

/** Getting to the Rewards hub and reading it. The reading itself lives in [BingHub]. */
class BingRewardsPanel(private val primitives: BingPrimitives) {

    /** Current hub state, or null when the hub isn't on screen. */
    internal suspend fun readHub(): HubState? = BingHub.read(primitives.host.snapshotTree(HUB_DEPTH))

    /**
     * Poll until the hub is up AND its numbers have settled: Bing animates the balance
     * counting up, so it only counts once two reads in a row agree. If that never
     * happens, returns what could be read by [timeoutMs] (null = no hub at all),
     * without a balance that was still moving.
     */
    internal suspend fun waitHub(timeoutMs: Long): HubState? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Int? = null
        while (true) {
            val hub = readHub()
            val settled = hub?.balance != null && hub.balance == last
            if (settled && hub?.today != null) return hub
            if (System.currentTimeMillis() >= deadline) return if (settled) hub else hub?.copy(balance = null)
            last = hub?.balance
            primitives.idle(250, 400)
        }
    }

    /**
     * Points earned in one activity since [before]. The hub opens with the old counter
     * and refreshes it a few seconds later, so this waits for the activity to finish and
     * only settles for less after [timeoutMs]. With [enough], that many points will do.
     * Null when it can't be read.
     */
    internal suspend fun gainSince(
        before: HubProgress?,
        timeoutMs: Long = 10_000L,
        enough: Int? = null,
        now: (HubState) -> HubProgress?,
    ): Int? {
        if (before == null || openHub() == null) return null
        val deadline = System.currentTimeMillis() + timeoutMs
        val expected = enough ?: (before.max - before.done)
        var gain: Int? = null
        while (true) {
            readHub()?.let { hub -> hub.gainSince(before, now(hub))?.let { gain = it } }
            if ((gain ?: -1) >= expected || System.currentTimeMillis() >= deadline) return gain
            primitives.idle(500, 800)
        }
    }

    /** Bring the hub on screen from wherever Bing is. */
    internal suspend fun openHub(): HubState? {
        if (!primitives.ensureBingForeground()) {
            FarmerLog.w("rewards panel: Bing didn't foreground")
            return null
        }
        if (readHub() != null) waitHub(HUB_LOAD_MS)?.let { return it }

        primitives.backToBingHome()
        primitives.idle(300, 700)
        if (tapRewardsEntry()) waitHub(HUB_LOAD_MS)?.let { return it }
        if (openAppsPanel() && tapRewardsEntry()) waitHub(HUB_LOAD_MS)?.let { return it }

        FarmerLog.w("rewards panel: entry not found. tree=\n${primitives.host.dumpTree(7)}")
        return null
    }

    private suspend fun tapRewardsEntry(): Boolean {
        val target = primitives.findByText(Label.REWARDS_ENTRY, 2_500L) ?: return false
        FarmerLog.d("rewards panel: entry via ${target.describe()}")
        return primitives.host.tap(target)
    }

    private suspend fun openAppsPanel(): Boolean {
        val apps = primitives.findByText(Label.APPS_BUTTON, 2_000L) ?: return false
        FarmerLog.d("rewards panel: opening apps grid via ${apps.describe()}")
        primitives.host.tap(apps); primitives.idle(1_200, 2_000)
        return true
    }

    private companion object {
        /** The hub's web nodes sit ~27 levels deep. */
        const val HUB_DEPTH = 40
        const val HUB_LOAD_MS = 10_000L
    }
}
