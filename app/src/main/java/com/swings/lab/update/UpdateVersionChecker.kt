package com.swings.lab.update

data class RemoteVersionInfo(
    val versionCode: Int,
    val versionName: String,
    val commit: String,
    val builtAt: String,
    val apkUrl: String,
    val notes: String,
    val apkSizeBytes: Long = 0L
)

object UpdateVersionChecker {

    const val AUTO_CHECK_COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L

    fun shouldRunAutoCheck(
        lastCheckMs: Long,
        nowMs: Long,
        cooldownMs: Long = AUTO_CHECK_COOLDOWN_MS
    ): Boolean {
        if (lastCheckMs <= 0L) return true
        return (nowMs - lastCheckMs) >= cooldownMs
    }

    fun shouldPromptAutoUpdate(remoteVersionCode: Int, dismissedVersionCode: Int): Boolean {
        return remoteVersionCode > dismissedVersionCode
    }

    fun parseVersionJson(json: String): RemoteVersionInfo? {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null

        val fields = parseFlatJsonObject(trimmed) ?: return null
        val versionCode = fields["versionCode"]?.toIntOrNull() ?: return null
        val versionName = fields["versionName"] ?: return null
        val apkUrl = fields["apkUrl"] ?: return null
        if (apkUrl.isBlank()) return null

        return RemoteVersionInfo(
            versionCode = versionCode,
            versionName = versionName,
            commit = fields["commit"].orEmpty(),
            builtAt = fields["builtAt"].orEmpty(),
            apkUrl = apkUrl,
            notes = fields["notes"].orEmpty(),
            apkSizeBytes = fields["apkSizeBytes"]?.toLongOrNull() ?: 0L
        )
    }

    fun isUpdateAvailable(
        currentVersionCode: Int,
        currentCommit: String,
        remote: RemoteVersionInfo
    ): Boolean {
        if (remote.versionCode > currentVersionCode) return true
        if (remote.versionCode == currentVersionCode &&
            currentCommit.isNotBlank() &&
            !currentCommit.equals("local", ignoreCase = true) &&
            remote.commit.isNotBlank() &&
            !remote.commit.equals(currentCommit, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    private fun parseFlatJsonObject(json: String): Map<String, String>? {
        val result = mutableMapOf<String, String>()
        var idx = 1
        val n = json.length

        fun skipWs() {
            while (idx < n && json[idx].isWhitespace()) idx++
        }

        fun readString(): String? {
            if (idx >= n || json[idx] != '"') return null
            idx++
            val sb = StringBuilder()
            while (idx < n) {
                val ch = json[idx++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (idx >= n) return null
                        when (val esc = json[idx++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (idx + 4 > n) return null
                                val hex = json.substring(idx, idx + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                idx += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        while (idx < n) {
            skipWs()
            if (idx < n && json[idx] == '}') return result
            val key = readString() ?: return null
            skipWs()
            if (idx >= n || json[idx] != ':') return null
            idx++
            skipWs()
            if (idx >= n) return null

            val value = if (json[idx] == '"') {
                readString() ?: return null
            } else {
                val start = idx
                while (idx < n && json[idx] != ',' && json[idx] != '}' && !json[idx].isWhitespace()) {
                    idx++
                }
                json.substring(start, idx)
            }
            result[key] = value
            skipWs()
            if (idx < n && json[idx] == ',') {
                idx++
            } else if (idx < n && json[idx] == '}') {
                return result
            } else {
                return null
            }
        }
        return null
    }
}
