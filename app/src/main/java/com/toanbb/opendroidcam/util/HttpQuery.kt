package com.toanbb.opendroidcam.util

import java.net.URLDecoder

object HttpQuery {
    fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) {
                null
            } else {
                try {
                    val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                    val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    k to v
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }.toMap()
    }

    fun parseToggle(value: String?, current: Boolean): Boolean {
        if (value == null) return !current
        return when (value.trim().lowercase()) {
            "on", "1", "true" -> true
            "off", "0", "false" -> false
            else -> !current
        }
    }
}
