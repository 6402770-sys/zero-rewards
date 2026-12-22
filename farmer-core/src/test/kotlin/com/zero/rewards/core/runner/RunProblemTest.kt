package com.zero.rewards.core.runner

import com.zero.rewards.core.automation.AutomationNode
import com.zero.rewards.core.automation.TreeNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RunProblemTest {

    @Test fun `a retry that works clears the problem`() {
        val health = RunHealth()
        health.failed(Phase.DAILY_SET, "3 pending, none paid")
        health.failed(Phase.SEARCH, "no searches landed")
        health.worked(Phase.DAILY_SET)
        assertEquals(listOf(RunProblem(Phase.SEARCH, "no searches landed")), health.problems)
    }

    @Test fun `a leftover task after a phase that worked is not a problem`() {
        val health = RunHealth()
        health.worked(Phase.MORE_ACTIVITIES)
        health.failed(Phase.MORE_ACTIVITIES, "1 pending, none paid")
        assertTrue(health.problems.isEmpty())
    }

    @Test fun `the report keeps the structure and drops the emails`() {
        fun node(text: String?, desc: String?) = AutomationNode(
            handle = 0, text = text, contentDescription = desc, viewId = "row", className = "android.view.View",
            packageName = "com.microsoft.bing", boundsL = 1, boundsT = 2, boundsR = 3, boundsB = 4,
            clickable = true, longClickable = false, scrollable = false, focusable = false,
            editable = false, enabled = true, visible = true,
        )
        val report = ScreenReport.format(
            listOf("phase: search"),
            listOf(TreeNode(node("some.one+x@example.com", null), 1), TreeNode(node(null, "Cuenta de a@b.co,\nactiva"), 2)),
        )
        assertFalse(report, '@' in report)
        assertTrue(report, """  1 View [1,2,3,4] click #row text="<email>"""" in report)
        assertTrue(report, "phase: search" in report && "Cuenta de <email>" in report && "activa" in report)
    }

    @Test fun `only the newest reports are kept`() {
        val dir = Files.createTempDirectory("reports").toFile()
        (10..29).forEach { File(dir, "202612$it-120000-search.txt").writeText("x") }
        ScreenReport.prune(dir)
        assertEquals((18..29).map { "202612$it-120000-search.txt" }, dir.list()!!.sorted())
        dir.deleteRecursively()
    }
}
