package com.zero.rewards.core.runner

import com.zero.rewards.core.account.Account
import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.Label
import com.zero.rewards.core.log.FarmerLog

/**
 * Opens every pending task of one hub section ("Conjunto diario" or "Más
 * actividades") and checks that Bing paid it.
 *
 * Which tasks are pending, and whether one got credited, comes from [BingHub], so a
 * task counts only when the hub stops offering its points. Bing credits these tasks
 * for opening them and staying a few seconds; pressing quiz / poll buttons is only
 * tried when the plain visit didn't pay.
 */
class BingHubTasksRunner internal constructor(
    private val primitives: BingPrimitives,
    private val section: HubSection,
) {
    private val panel = BingRewardsPanel(primitives)
    private val name = section.name.lowercase()

    suspend fun run(account: Account): TaskResult {
        val start = panel.openHub() ?: return TaskResult.Failed("rewards panel didn't open")
        val todo = start.pending(section) ?: return TaskResult.Failed("$name: section not found in the hub")
        FarmerLog.i("[${account.label}] $name: ${todo.size} pending ${todo.map { "${it.name} +${it.points}" }}")
        if (todo.isEmpty()) return TaskResult.Skipped("nothing pending")

        var points = 0
        var paid = 0
        for (task in todo) {
            if (visit(task, pressButtons = false) || visit(task, pressButtons = true)) {
                paid++
                points += task.points
                FarmerLog.i("[${account.label}] $name: '${task.name}' paid +${task.points}")
            } else {
                FarmerLog.w("[${account.label}] $name: '${task.name}' still pending after two visits")
            }
        }
        return if (paid == 0) TaskResult.Failed("$name: ${todo.size} pending tasks, none paid")
        else TaskResult.Ok(points, "$paid/${todo.size} tasks")
    }

    /** Open [task], stay, come back. True when the hub no longer offers its points. */
    private suspend fun visit(task: HubTask, pressButtons: Boolean): Boolean {
        val target = bringIntoView(task.key) ?: run {
            FarmerLog.w("  $name: couldn't bring '${task.name}' into view")
            return isPaid(task.key, 0L)
        }
        // A real gesture: these cards accept ACTION_CLICK without navigating.
        primitives.host.tapCoord(target.node.centerX.toFloat(), target.node.centerY.toFloat())
        if (!leftHub(6_000L)) {
            FarmerLog.w("  $name: tap on '${task.name}' didn't navigate")
            return isPaid(task.key, 0L)
        }
        // The "+10" shows up 5-7 s after the page opens (2026-12-22 run).
        primitives.idle(7_000, 8_500)
        if (pressButtons) pressActionButtons()

        if (panel.readHub() == null) primitives.host.back()
        if (panel.waitHub(6_000L) == null && panel.openHub() == null) return false
        return isPaid(task.key, 6_000L)
    }

    /** The hub is fully loaded and, twice in a row, no longer offers this task. */
    private suspend fun isPaid(key: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var gone = 0
        while (true) {
            val hub = panel.readHub()
            val pending = hub?.pending(section)
            val loaded = hub?.balance != null && hub.today != null && pending != null
            gone = if (loaded && pending!!.none { it.key == key }) gone + 1 else 0
            if (gone >= 2) return true
            if (gone == 0 && System.currentTimeMillis() >= deadline) return false
            primitives.idle(400, 600)
        }
    }

    /** True once Bing shows something other than the hub (an empty tree is mid-transition). */
    private suspend fun leftHub(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            primitives.idle(300, 450)
            if (panel.readHub() == null && primitives.host.snapshotTree(6).size > 3) return true
        }
        return false
    }

    /**
     * Scroll until the task is fully inside the tappable band and standing still.
     * Off-screen web nodes report bounds collapsed to the edge they left through
     * (zeros when above). If the first pass gets lost, restart from the top.
     */
    private suspend fun bringIntoView(key: String): HubTask? {
        val top = (primitives.host.screenHeight * 0.13).toInt()
        val bottom = (primitives.host.screenHeight * 0.88).toInt()
        repeat(2) { pass ->
            if (pass == 1) repeat(6) { primitives.scrollUp(0.75f); primitives.idle(180, 300) }
            var lastTop = Int.MIN_VALUE
            repeat(16) {
                val task = panel.readHub()?.pending(section)?.firstOrNull { it.key == key } ?: return null
                val n = task.node
                if (n.height > MIN_TASK_PX && n.boundsT >= top && n.boundsB <= bottom) {
                    if (n.boundsT == lastTop) return task
                    lastTop = n.boundsT
                    primitives.idle(250, 350)
                } else {
                    lastTop = Int.MIN_VALUE
                    if (n.boundsT < top) primitives.scrollUp(0.3f) else primitives.scrollDown(0.3f)
                    primitives.idle(500, 800)
                }
            }
        }
        return null
    }

    /** Quizzes and polls: press up to three known buttons, never on the bottom bar. */
    private suspend fun pressActionButtons() {
        val maxY = primitives.host.screenHeight * 0.85
        repeat(3) {
            val button = primitives.host.snapshotTree(40).map { it.node }.firstOrNull { n ->
                n.visible && n.height > 0 && n.boundsB < maxY &&
                    (n.text in Label.TASK_BUTTON || n.contentDescription in Label.TASK_OPTION)
            } ?: return
            FarmerLog.d("  $name: press '${(button.text ?: button.contentDescription)?.take(24)}'")
            primitives.host.tapCoord(button.centerX.toFloat(), button.centerY.toFloat())
            primitives.idle(1_200, 1_800)
        }
    }

    private companion object {
        /** Pending tasks are ~150-250 px tall; less is a clipped edge. */
        const val MIN_TASK_PX = 60
    }
}
