package com.github.kr328.clash.service

import android.content.Context

private val YAML_LINE_REGEX = Regex("""(?i)\byaml:\s*(?:unmarshal errors:\s*)?line\s+([1-9]\d{0,6})\b""")

/** Only a fixed description and an optional numeric line number can reach the notification. */
internal fun Context.profileFailureNotice(error: String): String {
    val message = error.take(2048)
    if (message.contains("yaml:", ignoreCase = true)) {
        val line = YAML_LINE_REGEX.find(message)?.groupValues?.get(1)?.toIntOrNull()
        return if (line != null) getString(R.string.update_notice_yaml_line, line)
        else getString(R.string.update_notice_yaml)
    }
    return if (message.contains("timeout", ignoreCase = true) ||
        message.contains("deadline exceeded", ignoreCase = true) ||
        message.contains("timed out", ignoreCase = true)
    ) getString(R.string.update_notice_timeout) else getString(R.string.update_notice_other)
}
