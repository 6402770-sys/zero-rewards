package com.zero.rewards.core.automation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Top level on purpose: an enum's companion doesn't exist yet while its entries are built.
private fun normalize(s: String): String = s.replace('\u00A0', ' ').trim().lowercase()

/**
 * Every word and element id the runners look for inside Bing, in one place.
 *
 * The built-in values always apply. `bing-labels.json` in the GitHub repo can ADD
 * values (see [LabelUpdates]), so a renamed button gets fixed without a new APK and a
 * bad file can never take away something that works. Added values are tried first.
 *
 * Spanish values were read from real dumps. English ones have never been checked on a phone.
 */
enum class Label(vararg builtIn: String) {
    // Element ids.
    HOME_ROOT_ID("compose_home_root"),
    HUB_ID("homePageWrapper", "dailyTaskPanel"),
    DAILY_SET_ID("dailySet"),
    MORE_ACTIVITIES_ID("moreActivities"),
    ACTIVITIES_ID("dailyActivities"),
    SEARCH_TASK_ID("search"),
    READ_TASK_ID("read"),

    // Rewards hub: whole texts.
    TODAY_TITLE("Puntos de hoy", "Today's points"),
    STREAK_TITLE("Intervalos diarios", "Daily streak"),
    DAILY_SET_TITLE("Conjunto diario", "Daily set"),
    ACTIVITIES_TITLE("Actividades diarias", "Daily activities"),
    MORE_ACTIVITIES_TITLE("Más actividades", "More activities"),
    HUB_FOOTER_TITLE("Canjea tus puntos", "Redeem your points"),
    POINTS_WORD("puntos", "points"),
    DAY_WORD("Day", "Día", "Dia"),
    CHECKED("checked", "completado", "marcado"),

    // Rewards hub: how an activity's description starts.
    SEARCH_TASK("Buscar", "Search"),
    READ_TASK("Leer", "Read"),

    // Buttons inside a task: whole texts.
    TASK_BUTTON(
        "Iniciar cuestionario", "Start quiz", "Iniciar", "Start", "Comenzar", "Begin",
        "Siguiente", "Next", "Continuar", "Continue", "Votar", "Vote", "Enviar", "Submit",
        "Finalizar", "Finish", "Hecho", "Done", "Jugar", "Play", "Mostrar respuesta", "Show answer",
    ),
    TASK_OPTION("Opción", "Option"),
    DISMISS_BUTTON(
        "Listo", "Done", "OK", "Aceptar", "Accept", "Continuar", "Continue",
        "Cerrar", "Close", "Seguir", "Got it",
    ),

    // Getting around: any part of a text, in this order.
    HOME_TAB("Inicio", "Home"),
    HOME_ONLY("Pregunta cualquier cosa", "Ask anything", "Ask me anything"),
    NOT_HOME(
        "Atrás", "Reenviar", "Sesión iniciada como", "Cambiar a otra cuenta",
        "CONJUNTO DIARIO", "Intervalos diarios", "Puntos de hoy", "Cuentas",
    ),
    REWARDS_ENTRY(
        "Rewards", "Puntos de hoy", "Today's points", "Recompensas", "Rachas", "Mis puntos", "My Rewards",
    ),
    APPS_BUTTON("Aplicaciones", "Apps", "Más", "More"),
    SEARCH_BAR(
        "Pregunta cualquier cosa", "Ask anything", "Ask me anything",
        "Buscar", "Search", "Barra de búsqueda",
    ),
    SEARCH_SUBMIT("Buscar", "Search", "Ir", "Go"),

    // News feed.
    BACK_BUTTON("Atrás", "Back"),
    BOTTOM_BAR("Inicio", "Home", "Cámara", "Camera", "Copilot"),
    AD_CHIP("Anuncio", "Patrocinado", "Ad", "Sponsored"),
    AD_PRIVACY("Privacidad de los anuncios", "Selección de anuncio"),
    VIDEO_WORD(
        "video", "videos", "vídeo", "vídeos", "Reproducir",
        "Dailymotion", "YouTube", "Vimeo", "TikTok", "Twitch",
    ),

    // Account switch.
    PROFILE_BUTTON("Perfil", "Profile", "Cuenta", "Account", "Avatar"),
    SWITCH_ICON("Reenviar", "Switch account", "Cambiar cuenta"),
    SWITCH_LINK(
        "Administrar cuentas", "Manage accounts", "Cambiar cuenta", "Switch account",
        "Switch to another account", "Cambiar a otra cuenta", "Cuentas", "Accounts",
    ),
    SETTINGS("Configuración", "Settings"),
    SETTINGS_ACCOUNTS("Cuentas", "Accounts", "Cuenta de Microsoft", "Microsoft account", "Administrar cuentas"),
    ROW_SELECTED("seleccionado", "selected"),
    SWITCH_CONFIRM(
        "Cambiar ahora", "Switch now", "Change now", "Cambiar cuenta", "Switch account",
        "Continuar", "Continue", "Confirmar", "Confirm", "Aceptar", "Accept", "Sí", "Yes",
    ),
    ACCOUNT_LIST_SCREEN("Sesión iniciada como", "Cambiar a otra cuenta", "Quitar cuenta"),
    ;

    /** Name of this label in the JSON file. */
    val key: String = name.lowercase()

    private val builtIn: List<String> = builtIn.toList()

    /** Current values, added ones first. */
    @Volatile
    var all: List<String> = this.builtIn
        private set

    @Volatile
    private var normalized: Set<String> = this.builtIn.map(::normalize).toSet()

    /** [text] is exactly one of the values, ignoring case. */
    operator fun contains(text: String?): Boolean = !text.isNullOrBlank() && normalize(text) in normalized

    /** Some value appears inside [text], ignoring case. */
    fun isPartOf(text: String?): Boolean = text != null && all.any { text.contains(it, ignoreCase = true) }

    /** [text] starts with some value, ignoring case. */
    fun starts(text: String): Boolean = all.any { text.startsWith(it, ignoreCase = true) }

    private fun setExtra(extra: List<String>) {
        all = (extra + builtIn).distinct()
        normalized = all.map(::normalize).toSet()
    }

    companion object {
        private const val MAX_EXTRA = 20
        private const val MAX_LENGTH = 80

        /**
         * Apply the additions in [json], replacing any earlier ones. Unknown labels are
         * ignored, so an old app can read a newer file. Throws, changing nothing, when the
         * file is malformed or a value is unreasonable.
         *
         * @return how many values were added
         */
        fun applyAdditions(json: String): Int {
            val add = Json.parseToJsonElement(json).jsonObject["add"]?.jsonObject.orEmpty()
            val extras = entries.associateWith { label ->
                add[label.key]?.jsonArray.orEmpty().map { it.jsonPrimitive.content.trim() }.also { values ->
                    require(values.size <= MAX_EXTRA) { "${label.key}: too many values" }
                    // One letter would match nearly anything on screen.
                    require(values.all { it.length in 2..MAX_LENGTH }) { "${label.key}: bad value length" }
                }
            }
            extras.forEach { (label, values) -> label.setExtra(values) }
            return extras.values.sumOf { it.size }
        }
    }
}
