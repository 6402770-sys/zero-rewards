package com.zero.rewards.core.runner

import android.content.Context
import android.os.Build
import com.zero.rewards.core.automation.AutomationHost
import com.zero.rewards.core.automation.BingPackage
import com.zero.rewards.core.automation.TreeNode
import com.zero.rewards.core.log.FarmerLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves what Bing was showing when a phase failed: the structure needed to fix a
 * selector (REGLA CERO), without having to reproduce the failure with a cable.
 *
 * Stays on the phone, in the app's own folder, with the emails removed. Pull it with
 * `adb pull /sdcard/Android/data/com.zero.rewards/files/reports`.
 */
internal object ScreenReport {
    private const val KEEP = 12
    private val EMAIL = Regex("""[^\s"<>]+@[^\s"<>]+""")

    suspend fun save(context: Context, host: AutomationHost, phase: Phase, reason: String) {
        runCatching {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "reports").apply { mkdirs() }
            val now = Date()
            val header = listOf(
                "phase: ${phase.kind}",
                "reason: $reason",
                "date: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)}",
                "bing: ${version(context, BingPackage.PACKAGE)}",
                "zero rewards: ${version(context, context.packageName)}",
                "android: ${Build.VERSION.RELEASE}, language ${Locale.getDefault().toLanguageTag()}",
                "screen: ${host.screenWidth}x${host.screenHeight}, showing ${host.currentPackage()}",
            )
            val file = File(dir, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now) + "-${phase.kind}.txt")
            file.writeText(format(header, host.snapshotTree(40)))
            prune(dir)
            FarmerLog.i("screen report saved: ${file.name}")
        }.onFailure { FarmerLog.w("couldn't save the screen report", it) }
    }

    /** One line per node: depth, class, bounds, flags, #id, text and description. */
    fun format(header: List<String>, tree: List<TreeNode>): String = buildString {
        header.forEach { appendLine(it) }
        appendLine()
        for ((n, depth) in tree) {
            append("  ".repeat(depth)).append(depth).append(' ').append(n.className?.substringAfterLast('.'))
            append(" [${n.boundsL},${n.boundsT},${n.boundsR},${n.boundsB}]")
            if (n.clickable) append(" click")
            if (n.scrollable) append(" scroll")
            if (n.editable) append(" edit")
            if (!n.visible) append(" hidden")
            n.viewId?.let { append(" #").append(it) }
            n.text?.takeIf { it.isNotBlank() }?.let { append(" text=\"").append(oneLine(it)).append('"') }
            n.contentDescription?.takeIf { it.isNotBlank() }?.let { append(" desc=\"").append(oneLine(it)).append('"') }
            n.hintText?.takeIf { it.isNotBlank() }?.let { append(" hint=\"").append(oneLine(it)).append('"') }
            appendLine()
        }
    }.replace(EMAIL, "<email>")

    /** Keeps the newest files; their names sort by date. */
    fun prune(dir: File) {
        dir.listFiles().orEmpty().filter { it.name.endsWith(".txt") }
            .sortedByDescending { it.name }.drop(KEEP).forEach { it.delete() }
    }

    private fun oneLine(s: String): String = s.replace(Regex("\\s+"), " ").trim()

    @Suppress("DEPRECATION")
    private fun version(context: Context, pkg: String): String = runCatching {
        context.packageManager.getPackageInfo(pkg, 0).let { "${it.versionName} (${it.longVersionCode})" }
    }.getOrDefault("?")
}
