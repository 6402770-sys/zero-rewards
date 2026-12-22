package com.zero.rewards.core.automation

import android.content.Context
import com.zero.rewards.core.log.FarmerLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Brings the [Label] additions published in the GitHub repo before each run.
 *
 * It's a plain download of a public file: nothing about the user or the phone is sent.
 * The file only holds words and ids to look for; it can't carry code. If it can't be
 * downloaded, or is broken, the last good copy is used, and the built-ins without one.
 */
object LabelUpdates {
    const val URL = "https://raw.githubusercontent.com/6402770-sys/zero-rewards/main/bing-labels.json"
    private const val MAX_BYTES = 64 * 1024L

    private val http by lazy { OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build() }

    suspend fun refresh(context: Context) {
        val result = refresh(File(context.filesDir, "bing-labels.json"), URL)
        FarmerLog.i("labels: $result")
    }

    /** Returns what ended up in use, for the log. */
    internal suspend fun refresh(cache: File, url: String): String = withContext(Dispatchers.IO) {
        val problem = try {
            val json = download(url)
            val added = Label.applyAdditions(json)
            runCatching { cache.writeText(json) }
            return@withContext "downloaded, $added added"
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        runCatching { "saved copy, ${Label.applyAdditions(cache.readText())} added ($problem)" }
            .getOrElse { "built-in only ($problem)" }
    }

    private fun download(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "ZeroRewards").build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = response.peekBody(MAX_BYTES + 1)
            check(body.contentLength() <= MAX_BYTES) { "file too big" }
            body.string()
        }
    }
}
