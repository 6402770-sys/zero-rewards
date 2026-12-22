package com.zero.rewards.core.runner

/** The parts of a run, as they are stored in the database and named to the user. */
enum class Phase(val kind: String, val title: String) {
    SWITCH_ACCOUNT("switch_account", "Account switch"),
    INTERVALOS("intervalos", "Daily streak"),
    DAILY_SET("daily_set", "Daily set"),
    MORE_ACTIVITIES("more_activities", "More activities"),
    SEARCH("search", "Searches"),
    READ_TO_EARN("read_to_earn", "Read to earn"),
    HUB("hub", "Rewards page"),
}

/** A phase that never did its job during a run, not even in the final sweep. */
data class RunProblem(val phase: Phase, val reason: String)

/**
 * Which phases of a run are broken. A phase that worked once is healthy: a leftover task
 * that the sweep couldn't finish is not a sign that Bing changed.
 */
internal class RunHealth {
    private val healthy = mutableSetOf<Phase>()
    private val broken = linkedMapOf<Phase, String>()

    val problems: List<RunProblem> get() = broken.map { (phase, reason) -> RunProblem(phase, reason) }

    fun worked(phase: Phase) {
        healthy += phase
        broken -= phase
    }

    fun failed(phase: Phase, reason: String) {
        if (phase !in healthy) broken[phase] = reason
    }
}
