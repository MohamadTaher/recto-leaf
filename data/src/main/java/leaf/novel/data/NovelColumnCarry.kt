package leaf.novel.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteAfterVersion
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfigurableDriver

/**
 * Carries the `is_novel` flag across upstream's schema upgrades.
 *
 * Our migration is always the last one, and each time upstream lands one with its number, ours moves up
 * past it. A database that ran ours under an earlier number would skip upstream's migration of that
 * number, so it is stepped back one version before the driver reads it and upstream's migrations run as
 * written. The flag shipped as 15, leaving a database at 16 with it in `mangas`, then as 20, leaving one
 * at 21 with it in `manga`.
 *
 * Upstream's 17 and 22 rebuild the table from column lists that have no `is_novel`, so the novel ids are
 * set aside before each rebuild and written back once our migration 23 has added the column again.
 */
object NovelColumnCarry {

    /** Each version a database that ran ours sits at, and the table that held the flag there. */
    private val FORK_VERSIONS = mapOf(16L to "mangas", 21L to "manga")

    /** Runs in the driver's `onConfigure`, before it compares the schema version. */
    suspend fun AndroidxSqliteConfigurableDriver.rewind() {
        val version = executePragmaQuery("user_version", { QueryResult.Value(it.apply { next() }.getLong(0)) })
            ?: return
        val table = FORK_VERSIONS[version] ?: return
        if (executePragmaQuery("table_info($table)", ::hasNovelColumn)) {
            executePragma("user_version = ${version - 1}")
        }
    }

    val callbacks = arrayOf(
        AndroidxSqliteAfterVersion(15) { driver -> driver.setAside(table = "mangas", id = "_id") },
        AndroidxSqliteAfterVersion(21) { driver -> driver.setAside(table = "manga", id = "id") },
        AndroidxSqliteAfterVersion(23) { driver ->
            val hasCarry = driver.executeQuery(
                null,
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'novel_carry'",
                { QueryResult.Value(it.next().value) },
                0,
            ).await()
            if (!hasCarry) return@AndroidxSqliteAfterVersion
            driver.execute(null, "UPDATE manga SET is_novel = 1 WHERE id IN (SELECT manga_id FROM novel_carry)", 0)
                .await()
            driver.execute(null, "DROP TABLE novel_carry", 0).await()
        },
    )

    private suspend fun SqlDriver.setAside(table: String, id: String) {
        val hasColumn = executeQuery(null, "PRAGMA table_info($table)", ::hasNovelColumn, 0).await()
        if (!hasColumn) return
        execute(null, "CREATE TABLE IF NOT EXISTS novel_carry(manga_id INTEGER NOT NULL PRIMARY KEY)", 0).await()
        execute(null, "INSERT OR IGNORE INTO novel_carry SELECT $id FROM $table WHERE is_novel = 1", 0).await()
    }

    private fun hasNovelColumn(cursor: SqlCursor): QueryResult<Boolean> {
        while (cursor.next().value) {
            if (cursor.getString(1) == "is_novel") return QueryResult.Value(true)
        }
        return QueryResult.Value(false)
    }
}
