package com.zero.rewards.core.runner

/**
 * Gets Bing's browser onto the active account when it stayed signed in to the previous
 * one (see [BingSearchRunner]): switches to another account and back, so Bing signs in again.
 *
 * Closing Bing would do it too, but Android refuses it to this app ("Invalid packageName",
 * Android 12, 2026-12-31).
 *
 * @param email the account being farmed
 * @param allEmails every account in the app; with no other one there is nothing to mix up
 */
internal class SessionFixer(
    private val email: String,
    allEmails: List<String>,
    private val switchTo: suspend (String) -> Boolean,
) {
    private val other = allEmails.firstOrNull { it.isNotBlank() && !it.equals(email, ignoreCase = true) }

    /** Set while Bing may be on another account. */
    private var strayed = false

    val canFix: Boolean get() = email.isNotBlank() && other != null

    /** False when it couldn't be done. Throws when Bing was left on another account. */
    suspend fun fix(): Boolean {
        if (!canFix || other == null) return false
        strayed = true
        val left = switchTo(other)
        // Even a switch that reported a failure may have gone through, so always come back.
        strayed = !(switchTo(email) || switchTo(email))
        requireAccount()
        return left
    }

    /** Throws when [fix] left Bing on another account: going on would farm the wrong one. */
    fun requireAccount() = check(!strayed) { "couldn't get back to this account" }
}
