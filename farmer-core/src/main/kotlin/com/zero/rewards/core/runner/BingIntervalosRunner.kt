package com.zero.rewards.core.runner

import com.zero.rewards.core.account.Account
import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.Label
import com.zero.rewards.core.log.FarmerLog

/**
 * Claims the "Intervalos diarios" streak coin at the top of the Rewards hub.
 *
 * [BingHub] says which coins there are and whether today's is claimed. Today's coin
 * goes first; if that doesn't claim it the others are tried, because Bing has also
 * accepted a tap on an already-checked day (2026-12-22, account on day 7).
 * Coins need a real gesture (tapCoord), never host.tap.
 */
class BingIntervalosRunner(private val primitives: BingPrimitives) {

    private val panel = BingRewardsPanel(primitives)

    suspend fun run(account: Account): TaskResult {
        val before = panel.openHub() ?: return TaskResult.Failed("rewards panel didn't open")
        if (before.streakClaimed) return TaskResult.Skipped("already claimed today")
        if (before.streakCoins.isEmpty()) return TaskResult.Failed("streak pending but no coins found")

        repeat(8) { primitives.scrollUp(0.75f); primitives.idle(180, 320) }
        primitives.idle(600, 1_000)

        val maxY = primitives.host.screenHeight * 0.88
        for (i in before.streakCoins.indices) {
            val coin = panel.readHub()?.streakCoins?.getOrNull(i) ?: break
            if (coin.height <= 0 || coin.boundsB > maxY) {
                FarmerLog.w("[${account.label}] intervalos: coin ${i + 1} is off screen")
                continue
            }
            FarmerLog.d("[${account.label}] intervalos: tap coin ${i + 1} @(${coin.centerX}, ${coin.centerY})")
            primitives.host.tapCoord(coin.centerX.toFloat(), coin.centerY.toFloat())
            primitives.idle(1_800, 2_600)
            dismissAwardPopup()
            if (panel.readHub() == null) {
                FarmerLog.d("[${account.label}] intervalos: details opened; back")
                primitives.host.back()
            }
            if (waitClaimed()) {
                val after = panel.waitHub(4_000L)?.balance
                val gained = if (before.balance != null && after != null) after - before.balance else null
                FarmerLog.i("[${account.label}] intervalos: claimed with coin ${i + 1}, gained ${gained ?: '?'}")
                return TaskResult.Ok(pointsClaimed = gained ?: 0, detail = "streak claimed")
            }
        }
        return TaskResult.Failed("tapped the streak coins but Bing didn't mark it as claimed")
    }

    private suspend fun waitClaimed(): Boolean {
        repeat(8) {
            if (panel.readHub()?.streakClaimed == true) return true
            primitives.idle(400, 600)
        }
        return false
    }

    /** A "+5 puntos" popup or confirmation may cover the next coin. */
    private suspend fun dismissAwardPopup() {
        val button = primitives.host.snapshotTree(40).map { it.node }.firstOrNull { n ->
            n.visible && n.height > 0 &&
                (n.text in Label.DISMISS_BUTTON || n.contentDescription in Label.DISMISS_BUTTON)
        } ?: return
        FarmerLog.d("intervalos: dismiss popup with '${button.text ?: button.contentDescription}'")
        primitives.host.tapCoord(button.centerX.toFloat(), button.centerY.toFloat())
        primitives.idle(400, 800)
    }

}
