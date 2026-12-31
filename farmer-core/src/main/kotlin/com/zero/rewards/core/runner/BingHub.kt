package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.AutomationNode
import com.zero.rewards.core.automation.Label
import com.zero.rewards.core.automation.TreeNode

/** An "N/M" points counter shown by Bing. */
internal data class HubProgress(val done: Int, val max: Int) {
    val isComplete: Boolean get() = max > 0 && done >= max

    /** Searches or articles needed to reach [goal] points. */
    fun timesTo(goal: Int = max): Int = ((goal - done).coerceAtLeast(0) + POINTS_EACH - 1) / POINTS_EACH

    companion object {
        /** What Bing pays per search and per article. */
        const val POINTS_EACH = 3
    }
}

/** The hub sections whose tasks are opened one by one. */
internal enum class HubSection(val id: Label, val title: Label) {
    DAILY_SET(Label.DAILY_SET_ID, Label.DAILY_SET_TITLE),
    MORE_ACTIVITIES(Label.MORE_ACTIVITIES_ID, Label.MORE_ACTIVITIES_TITLE),
}

/** A task that still offers [points] (0 = it didn't say how many). Bing drops it once it's paid. */
internal data class HubTask(val node: AutomationNode, val name: String, val points: Int) {
    val key: String get() = name.take(60).lowercase()
}

/** What the Rewards hub says right now. A null value means it wasn't found. */
internal data class HubState(
    val balance: Int?,
    val today: HubProgress?,
    val moreActivities: HubProgress?,
    /** "Buscar para ganar" / "Leer para ganar". Null + [activitiesClear] = finished, Bing hides it. */
    val search: HubProgress?,
    val reading: HubProgress?,
    /** The activities section is there and holds nothing pending that we failed to understand. */
    val activitiesClear: Boolean,
    val streakClaimed: Boolean,
    /** Daily streak coins, the unclaimed ones first. Empty once claimed: Bing collapses the row. */
    val streakCoins: List<AutomationNode>,
    private val sections: Map<HubSection, List<HubTask>>,
) {
    /** Pending tasks, or null when the section isn't in the hub at all. */
    fun pending(section: HubSection): List<HubTask>? = sections[section]

    val searchFinished: Boolean get() = finished(search)
    val readingFinished: Boolean get() = finished(reading)

    private fun finished(p: HubProgress?) = p?.isComplete ?: activitiesClear

    /** Points earned in an activity since [before]; null when either reading is missing. */
    fun gainSince(before: HubProgress?, now: HubProgress?): Int? = when {
        before == null -> null
        now != null -> now.done - before.done
        activitiesClear -> before.max - before.done
        else -> null
    }
}

/**
 * Pure reading of the Rewards hub from one accessibility snapshot.
 *
 * The hub is a web page (it can change without a Bing update), and its whole tree
 * is exposed at any scroll position: off-screen nodes only lose their bounds. So the
 * state is read by element id and wording, never by size or position, and sections
 * fall back to their title when an id disappears.
 *
 * Structure from the 2026-12-22 dump (Bing 34.7):
 *   #homePageWrapper > '26.497' 'puntos'
 *   #dailyTaskPanel  > 'Puntos de hoy' '30/120'
 *     #dailySet        > 'CONJUNTO DIARIO', tasks
 *     #dailyActivities > Views "Buscar para ganar, …, 0 de 60 puntos ganados" and "Leer para ganar, …"
 *     #more-activities-panel-title, '10/35', #moreActivities > tasks
 * A pending task is a clickable View whose desc is "name, description, gana 10 puntos",
 * nested twice with the same desc. Finished tasks and activities stop being clickable
 * and lose their desc, and a claimed streak leaves a clickable 'Intervalos diarios'.
 *
 * So "pending" means "still clickable and described", whatever the wording says: with
 * the ids in place this works in any language, and new wording can't pass for finished.
 */
internal object BingHub {
    private val TITLES = listOf(
        Label.TODAY_TITLE, Label.STREAK_TITLE, Label.DAILY_SET_TITLE,
        Label.ACTIVITIES_TITLE, Label.MORE_ACTIVITIES_TITLE, Label.HUB_FOOTER_TITLE,
    )
    private val COUNTER = Regex("""^(\d+)\s*/\s*(\d+)$""")
    private val NUMBER = Regex("""^\d{1,3}(?:[.,\s]?\d{3})*$""")
    private val DAY = Regex("""^(\D+?)[\s\u00A0]+(\d+)$""")
    /** The last number of "…, gana 10 puntos". */
    private val OFFER = Regex("""(\d+)\D*$""")
    /** The last two numbers of "…, 12 de 60 puntos ganados". */
    private val EARNED = Regex("""(\d+)\D{1,12}?(\d+)\D*$""")

    /** Null when the hub isn't on screen (or its tree hasn't loaded yet). */
    fun read(tree: List<TreeNode>): HubState? {
        if (tree.none { it.isId(Label.HUB_ID) || it.isId(Label.DAILY_SET_ID) || it.isId(Label.MORE_ACTIVITIES_ID) } &&
            tree.count { it.isTitle() } < 2
        ) return null
        val search = activity(tree, Label.SEARCH_TASK_ID, Label.SEARCH_TASK)
        val reading = activity(tree, Label.READ_TASK_ID, Label.READ_TASK)
        return HubState(
            balance = balance(tree),
            today = today(tree),
            moreActivities = counterAfter(tree, titleIndex(tree, Label.MORE_ACTIVITIES_TITLE)),
            search = search.firstNotNullOfOrNull { it.progress() },
            reading = reading.firstNotNullOfOrNull { it.progress() },
            activitiesClear = activitiesClear(tree, known = search + reading),
            streakClaimed = tree.any { it.node.clickable && it.node.contentDescription in Label.STREAK_TITLE },
            streakCoins = streakCoins(tree),
            sections = buildMap {
                for (s in HubSection.entries) section(tree, s.id, s.title)?.let { (nodes, byId) -> put(s, tasksOf(nodes, byId)) }
            },
        )
    }

    /** "26.497" followed by "puntos", or the first number of the page. */
    private fun balance(tree: List<TreeNode>): Int? {
        val texts = tree.mapNotNull { it.node.text?.trim()?.takeIf(String::isNotEmpty) }
        val text = texts.zipWithNext().firstOrNull { (n, word) -> NUMBER.matches(n) && word in Label.POINTS_WORD }?.first
            ?: tree.indexOfFirst { it.isId(Label.HUB_ID) }.takeIf { it >= 0 }
                ?.let { i -> subtree(tree, i).mapNotNull { it.node.text?.trim()?.takeIf(String::isNotEmpty) }.take(3) }
                ?.firstOrNull { NUMBER.matches(it) }
        return text?.filter(Char::isDigit)?.toIntOrNull()
    }

    /** The counter after "Puntos de hoy", or the one right above the daily set. */
    private fun today(tree: List<TreeNode>): HubProgress? =
        counterAfter(tree, tree.indexOfFirst { it.node.text in Label.TODAY_TITLE })
            ?: tree.take(tree.indexOfFirst { it.isId(Label.DAILY_SET_ID) }.coerceAtLeast(0))
                .takeLast(8).firstNotNullOfOrNull { it.counter() }

    /** First "N/M" shortly after [index], which is where Bing puts a section's counter. */
    private fun counterAfter(tree: List<TreeNode>, index: Int): HubProgress? =
        if (index < 0) null
        else tree.drop(index + 1).take(6).firstNotNullOfOrNull { it.counter() }

    /**
     * Each coin is the sibling right before its "Day N" label; claimed days hold a
     * "checked" image. Other streaks repeat the labels, so only the first series counts.
     */
    private fun streakCoins(tree: List<TreeNode>): List<AutomationNode> = firstDaySeries(tree)
        .mapNotNull { label -> (label - 1 downTo 0).firstOrNull { tree[it].depth <= tree[label].depth } }
        .filter { tree[it].node.text.isNullOrBlank() }
        .sortedBy { i -> subtree(tree, i).any { it.node.contentDescription in Label.CHECKED } }
        .map { tree[it].node }

    private fun firstDaySeries(tree: List<TreeNode>): List<Int> {
        val title = tree.indexOfFirst { it.node.text in Label.STREAK_TITLE }
        if (title < 0) return emptyList()
        var last = 0
        return (title + 1 until tree.size)
            .mapNotNull { i -> tree[i].day()?.let { i to it } }
            .takeWhile { (_, day) -> (day > last).also { last = day } }
            .map { it.first }
    }

    private fun TreeNode.day(): Int? = DAY.find(node.text?.trim().orEmpty())
        ?.takeIf { it.groupValues[1] in Label.DAY_WORD }?.groupValues?.get(2)?.toIntOrNull()

    /**
     * A finished activity stops being clickable, so a clickable one we can't read means
     * Bing renamed or reworded it. It must not pass for finished. Buttons are the
     * section's own controls ("Click to collapse").
     */
    private fun activitiesClear(tree: List<TreeNode>, known: List<TreeNode>): Boolean {
        val (nodes, _) = section(tree, Label.ACTIVITIES_ID, Label.ACTIVITIES_TITLE) ?: return false
        return nodes.filter { it.isTask() }.all { it in known && it.progress() != null }
    }

    /** The clickable nodes of one activity, by id or by how its description starts. */
    private fun activity(tree: List<TreeNode>, id: Label, name: Label): List<TreeNode> {
        val byId = tree.indexOfFirst { it.isId(id) }
        return (if (byId >= 0) subtree(tree, byId) else tree.filter { name.starts(it.desc()) }).filter { it.isTask() }
    }

    private fun TreeNode.progress(): HubProgress? =
        EARNED.find(desc())?.let { HubProgress(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

    /** The nodes of a section and whether it was found by its id, or null when it isn't there. */
    private fun section(tree: List<TreeNode>, id: Label, title: Label): Pair<List<TreeNode>, Boolean>? {
        val byId = tree.indexOfFirst { it.isId(id) }
        if (byId >= 0) return subtree(tree, byId) to true
        val byTitle = titleIndex(tree, title)
        return if (byTitle < 0) null else tree.drop(byTitle + 1).takeWhile { !it.isTitle() } to false
    }

    /** The LAST match: "CONJUNTO DIARIO" is also the title of a streak card further up. */
    private fun titleIndex(tree: List<TreeNode>, title: Label): Int = tree.indexOfLast { it.node.text in title }

    /** Found by title, the section's end is a guess, so there only what offers points counts. */
    private fun tasksOf(nodes: List<TreeNode>, byId: Boolean): List<HubTask> = nodes
        .filter { it.isTask() }
        .distinctBy { it.desc() }
        .map { HubTask(it.node, it.desc().substringBefore(", "), OFFER.find(it.desc())?.groupValues?.get(1)?.toIntOrNull() ?: 0) }
        .filter { byId || it.points > 0 }

    /** Buttons are the section's own controls ("Click to collapse"). */
    private fun TreeNode.isTask(): Boolean =
        node.clickable && desc().isNotEmpty() && node.className?.endsWith("Button") != true

    /** Pre-order descendants of the node at [index]. */
    private fun subtree(tree: List<TreeNode>, index: Int): List<TreeNode> =
        tree.drop(index + 1).takeWhile { it.depth > tree[index].depth }

    private fun TreeNode.isId(label: Label): Boolean = node.viewId?.substringAfterLast('/') in label
    private fun TreeNode.isTitle(): Boolean = TITLES.any { node.text in it }
    private fun TreeNode.desc(): String = node.contentDescription?.trim().orEmpty()
    private fun TreeNode.counter(): HubProgress? =
        COUNTER.find(node.text?.trim().orEmpty())?.let { HubProgress(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
}
