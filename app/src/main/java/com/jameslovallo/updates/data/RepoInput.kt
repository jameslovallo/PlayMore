package com.jameslovallo.updates.data

/** Turns user input such as "owner/repo" or a GitHub URL into "owner/repo". */
object RepoInput {
    private val PART = Regex("^[A-Za-z0-9._-]+$")
    private val GITHUB_HOSTS = setOf("github.com", "www.github.com", "m.github.com")

    fun parse(input: String): String? {
        var text = input.trim()
        if (text.isEmpty()) return null
        text = text.substringBefore('?').substringBefore('#').trimEnd('/')
        val lower = text.lowercase()
        val hasScheme = lower.startsWith("https://") || lower.startsWith("http://")
        val hostAndPath = when {
            hasScheme -> text.substringAfter("://")
            GITHUB_HOSTS.any { lower.startsWith("$it/") } -> text
            else -> null
        }
        val path = if (hostAndPath != null) {
            val host = hostAndPath.substringBefore('/').lowercase()
            if (host !in GITHUB_HOSTS) return null
            hostAndPath.substringAfter('/', "")
        } else {
            text
        }
        var parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        // A plain "owner/repo" must not have extra path segments. GitHub URLs may point at a release or file.
        if (parts.size > 2 && hostAndPath == null) return null
        parts = parts.take(2)
        val owner = parts[0]
        val repo = parts[1].let { if (it.endsWith(".git", ignoreCase = true)) it.dropLast(4) else it }
        if (!valid(owner) || !valid(repo)) return null
        if (owner == "." || owner == ".." || repo == "." || repo == "..") return null
        return "$owner/$repo"
    }

    private fun valid(part: String): Boolean = part.isNotEmpty() && PART.matches(part)
}
