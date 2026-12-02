package cn.paperforge.network

/** A file in the update folder: name only, no path. */
data class StoredFile(val name: String, val bytes: Long)

/** A row of downloads.json. */
data class StoredRecord(
    val sha256: String,
    val packageName: String,
    val versionCode: Long,
    val state: String,
)

/**
 * What a cleanup removes: whole downloads (the APK, its verification report and any partial file), and the
 * download rows that go with them. [packages] counts downloads with an APK or a partial file, the "安装包" a
 * user thinks of.
 */
data class CleanupPlan(val files: List<StoredFile>, val records: Set<String>, val packages: Int) {
    val bytes: Long
        get() = files.sumOf { it.bytes }

    val empty: Boolean
        get() = files.isEmpty() && records.isEmpty()
}

/**
 * Which downloaded update files are no longer of use. Pure; the folder is read and changed by [UpdateFiles].
 *
 * Never removed: a download that is waiting, running or being verified (by its row, or by unfinished work), a
 * newer version that is ready to install, a paused newer download (it resumes from its partial file), and any
 * file whose name is not `<sha256>.apk`, `<sha256>.apk.json` or `<sha256>.part` (downloads.json among them).
 *
 * Removed:
 * - superseded downloads: the version is the installed one or older, so the system would refuse it anyway (the
 *   verifier requires a newer version code);
 * - in the integrated app, downloads of the old separate Office/Formats/Network packages, which are not installed;
 * - files that no row describes (left by an interrupted write);
 * - unless [supersededOnly], the partial file of a failed download (a retry starts again).
 */
object UpdateCleanup {
    val ACTIVE = setOf("WAITING", "RUNNING", "VERIFYING")
    private val NAME = Regex("([0-9a-f]{64})(\\.apk|\\.apk\\.json|\\.part)")

    fun plan(
        files: List<StoredFile>,
        records: List<StoredRecord>,
        installed: Map<String, Long>,
        integrated: Boolean,
        running: Set<String> = emptySet(),
        supersededOnly: Boolean = false,
    ): CleanupPlan {
        val bySha = records.associateBy { it.sha256 }
        val removeRecords = mutableSetOf<String>()
        val removeFiles = mutableListOf<StoredFile>()
        val partialOnly = mutableSetOf<String>()
        for (record in records) {
            if (record.state in ACTIVE || record.sha256 in running) continue
            val current = installed[record.packageName]
            val superseded =
                if (current != null) record.versionCode <= current
                else integrated && record.packageName != INTEGRATED_PACKAGE_HINT
            if (superseded) removeRecords += record.sha256
            else if (!supersededOnly && record.state == "FAILED") partialOnly += record.sha256
        }
        for (file in files) {
            val match = NAME.matchEntire(file.name) ?: continue
            val sha = match.groupValues[1]
            val suffix = match.groupValues[2]
            if (sha in running) continue
            val record = bySha[sha]
            val remove =
                when {
                    record == null -> true
                    sha in removeRecords -> true
                    sha in partialOnly -> suffix == ".part"
                    else -> false
                }
            if (remove) removeFiles += file
        }
        val packages =
            removeFiles
                .filter { it.name.endsWith(".apk") || it.name.endsWith(".part") }
                .map { it.name.take(64) }
                .toSet()
                .size
        return CleanupPlan(removeFiles.sortedBy { it.name }, removeRecords, packages)
    }

    /**
     * In the integrated app [installed] lists only the app itself, so a row for another package is an old
     * separate module. The app's own rows always carry its package name, which [installed] contains; this hint
     * only matters if the app could not read its own version, and then nothing of its own is removed.
     */
    private const val INTEGRATED_PACKAGE_HINT = "cn.paperforge.app"

    /** "189.3 MB" style, one decimal, for the cleanup line and its confirmation. */
    fun size(bytes: Long): String =
        when {
            bytes >= 1_000_000_000 -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
            bytes >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1e6)
            bytes >= 1_000 -> String.format(java.util.Locale.ROOT, "%.0f KB", bytes / 1e3)
            else -> "$bytes B"
        }
}
