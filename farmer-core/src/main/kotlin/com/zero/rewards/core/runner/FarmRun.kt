package com.zero.rewards.core.runner

import android.content.Context
import com.zero.rewards.core.account.Account
import com.zero.rewards.core.automation.AutomationHost
import com.zero.rewards.core.automation.BingPrimitives
import com.zero.rewards.core.automation.LabelUpdates
import com.zero.rewards.core.db.FarmerDatabase
import com.zero.rewards.core.db.entity.PointLedgerEntity
import com.zero.rewards.core.db.entity.RunEntity
import com.zero.rewards.core.db.entity.TaskEntity
import com.zero.rewards.core.log.FarmerLog
import com.zero.rewards.core.market.MarketConfig
import com.zero.rewards.core.search.StaticTermSource
import com.zero.rewards.core.search.TermPool
import com.zero.rewards.core.search.WikipediaRandomSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.random.Random

/**
 * One full farm pass for an account on the Bing android app.
 *
 * Phase order (each skippable per [Account] flags):
 *   0. Account switch — ensure the Bing app is on this account's MSA
 *   1. Intervalos diarios (streak coins)   — scroll to top, tap coins
 *   2. Daily set (3 tasks)                 — scroll to section, tap each pending
 *   3. More activities (variable tasks)    — scroll to section, tap each pending
 *   4. Search N times
 *   5. Read-to-earn (up to 10 articles)
 *   6. Final sweep — read the Rewards hub, retry whatever it still shows as
 *      pending (searches and articles too), and take the account's real balance from it.
 */
class FarmRun(
    private val context: Context,
    private val db: FarmerDatabase,
    private val host: AutomationHost,
) {
    private val health = RunHealth()

    private fun newPool(account: Account): TermPool {
        val market = MarketConfig.forCode(account.market) ?: MarketConfig.DEFAULT
        val sources = buildList {
            market.bakedWordlist?.let { add(StaticTermSource(it)) }
            add(WikipediaRandomSource(lang = market.wikiLang))
        }
        return TermPool(sources)
    }

    /** Runs every enabled phase and returns the ones that are broken. */
    suspend fun execute(account: Account): List<RunProblem> {
        val startedAt = System.currentTimeMillis()
        val runId = db.runDao().insertRun(
            RunEntity(
                accountId = account.id,
                startedAtEpochMs = startedAt,
                finishedAtEpochMs = null,
                status = "running",
                pointsBefore = account.lastKnownPoints,
                pointsAfter = account.lastKnownPoints,
                errorMessage = null,
            ),
        )
        if (!host.isAvailable) {
            db.runDao().updateRun(
                RunEntity(
                    id = runId, accountId = account.id,
                    startedAtEpochMs = startedAt, finishedAtEpochMs = System.currentTimeMillis(),
                    status = "failed", pointsBefore = account.lastKnownPoints,
                    pointsAfter = account.lastKnownPoints,
                    errorMessage = "AccessibilityService not enabled",
                ),
            )
            return listOf(RunProblem(Phase.HUB, "Accessibility is off"))
        }

        LabelUpdates.refresh(context)
        val primitives = BingPrimitives(host)
        val switcher = BingAccountSwitcher(primitives)
        val panel = BingRewardsPanel(primitives)
        val session = SessionFixer(
            email = account.bingEmail,
            allEmails = db.accountDao().all().map { it.bingEmail },
            switchTo = switcher::switchTo,
        )
        val searches = BingSearchRunner(primitives, newPool(account), account.searchCount) {
            // Leaves a trace of when this happens: a run that recovers has no other report.
            if (session.canFix) {
                FarmerLog.i("session: searches weren't counted, switching to another account and back")
                ScreenReport.save(context, host, Phase.SEARCH, "first searches weren't counted, switching account and back")
            }
            session.fix()
        }

        var totalPoints = 0
        var balanceBefore: Int? = null
        var balanceAfter: Int? = null

        try {
            // Defensive relaunch: kill any leftover Bing state from a prior run
            // (results page, Cuentas screen, mid-quiz, whatever). This fixes the
            // "run doesn't work after the first one" bug.
            FarmerLog.d("relaunching Bing from scratch")
            host.launchApp(com.zero.rewards.core.automation.BingPackage.PACKAGE)
            host.waitForPackage(com.zero.rewards.core.automation.BingPackage.PACKAGE, 10_000L)
            delay(1_200L)

            // Phase 0: account switch — only if email provided AND not already active.
            // BingAccountSwitcher short-circuits if the target is already the active
            // account, returning Ok without any UI changes.
            if (account.bingEmail.isNotBlank()) {
                val switched = runPhase(runId, Phase.SWITCH_ACCOUNT, null, { totalPoints += it }, account) {
                    if (StructureDumpMode.SWITCHER) {
                        switcher.dumpStructure()
                        TaskResult.Skipped("structure dump mode — see SWITCHER DUMP log")
                    } else if (switcher.switchTo(account.bingEmail)) TaskResult.Ok(0, "on ${account.bingEmail}")
                    else TaskResult.Failed("couldn't switch to this account")
                }
                // Going on would farm, and save the points of, whichever account is open.
                if (!switched) throw IllegalStateException("couldn't switch account")
                delay(Random.nextLong(800L, 2_000L))
            }

            balanceBefore = panel.openHub()?.balance

            // Phase 1: Intervalos diarios — tap streak coin tiles (top of hub).
            if (account.farmIntervalos) {
                runPhase(runId, Phase.INTERVALOS, null, { totalPoints += it }, account) {
                    BingIntervalosRunner(primitives).run(account)
                }
                delay(Random.nextLong(1_000L, 2_500L))
            }

            // Phase 2: Daily set — scroll to CONJUNTO DIARIO section, tap pending tiles.
            if (account.farmDailySet) {
                runPhase(runId, Phase.DAILY_SET, null, { totalPoints += it }, account) {
                    BingHubTasksRunner(primitives, HubSection.DAILY_SET).run(account)
                }
                delay(Random.nextLong(1_500L, 4_000L))
            }

            // Phase 3: More activities — scroll to MÁS ACTIVIDADES, tap all pending.
            if (account.farmMoreActivities) {
                runPhase(runId, Phase.MORE_ACTIVITIES, null, { totalPoints += it }, account) {
                    BingHubTasksRunner(primitives, HubSection.MORE_ACTIVITIES).run(account)
                }
                delay(Random.nextLong(2_000L, 5_000L))
            }

            // Phase 4: Search.
            if (account.farmSearch && account.searchCount > 0) {
                runPhase(runId, Phase.SEARCH, null, { totalPoints += it }, account) {
                    searches.run(account)
                }
                session.requireAccount()
                delay(Random.nextLong(2_000L, 5_000L))
            }

            // Phase 5: Read-to-earn.
            if (account.farmReadToEarn) {
                runPhase(runId, Phase.READ_TO_EARN, null, { totalPoints += it }, account) {
                    BingReadToEarnRunner(primitives).run(account)
                }
                delay(Random.nextLong(1_500L, 3_500L))
            }

            // Phase 6: Final sweep — the hub says what is still pending, so only
            // that gets retried.
            val hub = panel.openHub()
            if (hub == null) {
                health.failed(Phase.HUB, "couldn't read the Rewards page")
                ScreenReport.save(context, host, Phase.HUB, "couldn't read the Rewards page")
            } else {
                for ((enabled, phase, section) in listOf(
                    Triple(account.farmDailySet, Phase.DAILY_SET, HubSection.DAILY_SET),
                    Triple(account.farmMoreActivities, Phase.MORE_ACTIVITIES, HubSection.MORE_ACTIVITIES),
                )) {
                    val left = hub.pending(section)?.size ?: 0
                    if (!enabled || left == 0) continue
                    FarmerLog.i("final sweep: $left still pending in ${phase.kind}")
                    runPhase(runId, phase, "sweep", { totalPoints += it }, account) {
                        BingHubTasksRunner(primitives, section).run(account)
                    }
                }
                // Both runners read the counter themselves and only do what is missing.
                if (account.farmSearch && searches.missing(hub.search) > 0) {
                    FarmerLog.i("final sweep: searches at ${hub.search?.done}/${hub.search?.max}")
                    runPhase(runId, Phase.SEARCH, "sweep", { totalPoints += it }, account) { searches.run(account) }
                    session.requireAccount()
                }
                if (account.farmReadToEarn && hub.reading?.isComplete == false) {
                    FarmerLog.i("final sweep: reading at ${hub.reading.done}/${hub.reading.max}")
                    runPhase(runId, Phase.READ_TO_EARN, "sweep", { totalPoints += it }, account) {
                        BingReadToEarnRunner(primitives).run(account)
                    }
                }
                val end = panel.openHub() ?: hub
                balanceAfter = end.balance
                FarmerLog.i("[${account.label}] hub: balance ${balanceBefore ?: '?'} -> ${end.balance ?: '?'}, " +
                    "today ${end.today?.done}/${end.today?.max}, " +
                    "more ${end.moreActivities?.done}/${end.moreActivities?.max}")
            }
            primitives.backToBingHome()
            FarmerLog.i("final sweep complete for ${account.label}")
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive() // Stopped by the user: not a failure.
            FarmerLog.e("run ended early for ${account.label}", t)
            if (health.problems.isEmpty()) health.failed(Phase.HUB, "stopped by an error: ${t.message}")
        }

        val problems = health.problems
        val finishedAt = System.currentTimeMillis()
        // Bing's own balance when it could be read; the sum of the phases otherwise.
        val pointsBefore = balanceBefore ?: account.lastKnownPoints
        val newPoints = balanceAfter ?: (pointsBefore + totalPoints)
        db.runDao().updateRun(
            RunEntity(
                id = runId, accountId = account.id,
                startedAtEpochMs = startedAt, finishedAtEpochMs = finishedAt,
                status = if (problems.isEmpty()) "ok" else "partial",
                pointsBefore = pointsBefore, pointsAfter = newPoints,
                errorMessage = problems.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.phase.title },
            ),
        )
        // An account that couldn't be opened didn't run today: the streak reminder must still fire.
        if (problems.none { it.phase == Phase.SWITCH_ACCOUNT }) db.accountDao().markRun(account.id, finishedAt, newPoints)
        return problems
    }

    /** Runs one phase and records how it went. False when it failed. */
    private suspend fun runPhase(
        runId: Long,
        phase: Phase,
        subKind: String?,
        addPoints: (Int) -> Unit,
        account: Account,
        block: suspend () -> TaskResult,
    ): Boolean {
        val kind = phase.kind
        val taskStarted = System.currentTimeMillis()
        val taskId = db.runDao().insertTask(
            TaskEntity(
                runId = runId, kind = kind, subKind = subKind,
                status = "running", pointsClaimed = 0,
                startedAtEpochMs = taskStarted, finishedAtEpochMs = null, detail = null,
            ),
        )
        val result = runCatching { block() }.getOrElse {
            currentCoroutineContext().ensureActive() // Stopped by the user: not a failure.
            TaskResult.Failed("exception: ${it.message}", it)
        }
        val finishedAt = System.currentTimeMillis()
        val label = subKind?.let { "$kind/$it" } ?: kind
        return when (result) {
            is TaskResult.Ok -> {
                health.worked(phase)
                addPoints(result.pointsClaimed)
                db.runDao().updateTask(
                    TaskEntity(
                        id = taskId, runId = runId, kind = kind, subKind = subKind,
                        status = "ok", pointsClaimed = result.pointsClaimed,
                        startedAtEpochMs = taskStarted, finishedAtEpochMs = finishedAt, detail = result.detail,
                    ),
                )
                db.pointLedgerDao().insert(
                    PointLedgerEntity(
                        accountId = account.id, epochMs = finishedAt,
                        delta = result.pointsClaimed, reason = label,
                    ),
                )
                true
            }
            is TaskResult.Skipped -> {
                health.worked(phase)
                db.runDao().updateTask(
                    TaskEntity(
                        id = taskId, runId = runId, kind = kind, subKind = subKind,
                        status = "skipped", pointsClaimed = 0,
                        startedAtEpochMs = taskStarted, finishedAtEpochMs = finishedAt, detail = result.reason,
                    ),
                )
                true
            }
            is TaskResult.Failed -> {
                FarmerLog.w("$label failed for ${account.label}: ${result.reason}", result.cause)
                health.failed(phase, result.reason)
                ScreenReport.save(context, host, phase, result.reason)
                db.runDao().updateTask(
                    TaskEntity(
                        id = taskId, runId = runId, kind = kind, subKind = subKind,
                        status = "failed", pointsClaimed = 0,
                        startedAtEpochMs = taskStarted, finishedAtEpochMs = finishedAt, detail = result.reason,
                    ),
                )
                false
            }
        }
    }
}
