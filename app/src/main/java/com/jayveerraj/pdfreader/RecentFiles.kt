package com.jayveerraj.pdfreader

/** A PDF the user opened before. [page] is zero-based. */
data class RecentFile(val uri: String, val name: String, val page: Int)

object RecentFiles {
    const val MAX = 20

    /** One file per line: `page<TAB>uri<TAB>name`. */
    fun encode(files: List<RecentFile>): String =
        files.joinToString("\n") { "${it.page}\t${it.uri}\t${clean(it.name)}" }

    fun decode(text: String?): List<RecentFile> =
        text.orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3 || parts[1].isBlank()) return@mapNotNull null
            RecentFile(uri = parts[1], name = parts[2], page = parts[0].toIntOrNull()?.coerceAtLeast(0) ?: 0)
        }.toList()

    /** Puts [file] at the top, replacing an older entry for the same file, and keeps at most [MAX]. */
    fun add(files: List<RecentFile>, file: RecentFile): List<RecentFile> =
        (listOf(file) + files.filter { it.uri != file.uri }).take(MAX)

    private fun clean(name: String) = name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
}
