package com.guarddroid.app

/** Commands the owner can send by SMS. Every command requires the secret code. */
enum class Command {
    LOCATE,
    WAKE,
    TRACK,
    TRACK_STOP,
    DATA_ON,
    DATA_OFF,
    WIFI_ON,
    WIFI_OFF,
    LOC_ON,
    LOC_OFF,
    AIRPLANE_OFF,
    RING,
    FLASH,
    MSG,
    STOP,
    LOCK,
    STATUS,
    HELP,
    NONE,
}

object CommandRouter {

    /** Codes shorter than this are rejected to avoid accidental triggers. */
    const val MIN_CODE_LEN = 4

    /**
     * Returns the command if [body] contains the secret [code] as a standalone
     * token, else [Command.NONE]. Code alone = LOCATE.
     */
    fun parse(body: String, code: String): Command {
        val c = code.trim()
        if (c.length < MIN_CODE_LEN) return Command.NONE
        if (!containsToken(body, c)) return Command.NONE

        val rest = stripToken(body, c).trim().uppercase()
        return when {
            rest.contains("TRACK STOP") || rest.contains("STOP TRACK") || rest.contains("TRACKOFF") || rest.contains("TRACK OFF") ->
                Command.TRACK_STOP
            rest.contains("TRACK") -> Command.TRACK
            hasToken(rest, "MSG") || hasToken(rest, "PESAN") -> Command.MSG
            hasToken(rest, "FLASH") || hasToken(rest, "SENTER") -> Command.FLASH
            hasToken(rest, "WAKE") || rest.contains("ALL ON") || rest.contains("ALLON") ||
                rest.contains("FULL ON") || hasToken(rest, "HIDUPKAN") -> Command.WAKE
            rest.contains("AIRPLANE OFF") || rest.contains("AIRPLANEOFF") || rest.contains("PESAWAT OFF") ->
                Command.AIRPLANE_OFF
            rest.contains("DATA OFF") || rest.contains("DATAOFF") -> Command.DATA_OFF
            rest.contains("DATA ON") || rest.contains("DATAON") || rest == "DATA" -> Command.DATA_ON
            rest.contains("WIFI OFF") || rest.contains("WIFIOFF") -> Command.WIFI_OFF
            rest.contains("WIFI ON") || rest.contains("WIFION") || rest == "WIFI" -> Command.WIFI_ON
            rest.contains("LOC OFF") || rest.contains("LOCOFF") || rest.contains("GPS OFF") -> Command.LOC_OFF
            rest.contains("LOC ON") || rest.contains("LOCON") || rest.contains("GPS ON") -> Command.LOC_ON
            rest.contains("LOCK") -> Command.LOCK
            rest.contains("STOP") || rest.contains("SILENCE") -> Command.STOP
            rest.contains("RING") || rest.contains("ALARM") -> Command.RING
            rest.contains("STATUS") -> Command.STATUS
            rest.contains("HELP") -> Command.HELP
            else -> Command.LOCATE
        }
    }

    /** Extracts the custom message text after `MSG` / `PESAN`, stripping code and optional PIN. */
    fun extractMessage(body: String, code: String, pin: String = ""): String {
        var cleaned = stripToken(body, code.trim())
        val trimmedPin = pin.trim()
        if (trimmedPin.isNotEmpty() && containsToken(cleaned, trimmedPin)) {
            cleaned = stripToken(cleaned, trimmedPin)
        }
        val match = Regex("(^|\\s)(MSG|PESAN)(\\s+|$)", RegexOption.IGNORE_CASE).find(cleaned)
        return if (match != null) {
            cleaned.substring(match.range.last + 1).trim()
        } else {
            cleaned.trim()
        }
    }

    /** True if [token] appears in [body] as a whole, delimited token (case-insensitive). */
    fun hasToken(body: String, token: String): Boolean = containsToken(body, token)

    private fun containsToken(body: String, code: String): Boolean {
        val pattern = Regex(
            "(^|\\s)" + Regex.escape(code) + "($|\\s)",
            RegexOption.IGNORE_CASE,
        )
        return pattern.containsMatchIn(body)
    }

    private fun stripToken(body: String, code: String): String =
        Regex("(^|\\s)" + Regex.escape(code) + "($|\\s)", RegexOption.IGNORE_CASE)
            .replaceFirst(body, " ")
}
