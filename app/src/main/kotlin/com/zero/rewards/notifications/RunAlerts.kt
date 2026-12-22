package com.zero.rewards.notifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.zero.rewards.MainActivity
import com.zero.rewards.ZeroApp
import com.zero.rewards.core.account.Account
import com.zero.rewards.core.runner.Phase
import com.zero.rewards.core.runner.RunProblem

/**
 * Tells the user that part of a run stopped working, which until now only reached the
 * database. One notification per account; a clean run takes it away.
 */
object RunAlerts {
    private const val ID = 43
    private const val TAG_ACCESSIBILITY = "accessibility"

    fun update(context: Context, account: Account, problems: List<RunProblem>) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(TAG_ACCESSIBILITY, ID)
        if (problems.isEmpty()) {
            nm.cancel(account.id, ID)
            return
        }
        // No email or reason here: it can show on the lock screen.
        val names = problems.joinToString(", ") { nameOf(it.phase) }
        post(
            context, nm, account.id,
            title = "Algo dejó de funcionar en la cuenta ${account.label}",
            body = "No funcionó: $names. Puede que Bing haya cambiado. Guardé un informe de la pantalla para arreglarlo.",
        )
    }

    fun accessibilityOff(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        post(
            context, nm, TAG_ACCESSIBILITY,
            title = "No se pudo farmear",
            body = "Android apagó la Accesibilidad de Zero Rewards. Volvé a activarla y corré de nuevo.",
        )
    }

    private fun post(context: Context, nm: NotificationManager, tag: String, title: String, body: String) {
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            tag, ID,
            NotificationCompat.Builder(context, ZeroApp.CHANNEL_PROBLEMS)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build(),
        )
    }

    private fun nameOf(phase: Phase): String = when (phase) {
        Phase.SWITCH_ACCOUNT -> "cambio de cuenta"
        Phase.INTERVALOS -> "racha diaria"
        Phase.DAILY_SET -> "conjunto diario"
        Phase.MORE_ACTIVITIES -> "más actividades"
        Phase.SEARCH -> "búsquedas"
        Phase.READ_TO_EARN -> "leer para ganar"
        Phase.HUB -> "panel de Rewards"
    }
}
