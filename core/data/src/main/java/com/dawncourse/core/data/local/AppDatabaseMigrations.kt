package com.dawncourse.core.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 历史兼容数据库 schema 的迁移集合。
 *
 * 已发布 tag 均为 v5。v3 与 v4 仅用于兼容预发布开发阶段可能遗留的数据库，
 * v4→v5 仍只保留为 SQL 合约，不能将任一迁移视为真实发布升级路径。
 */
object AppDatabaseMigrations {

    /** 预发布历史兼容 schema v3 直接升级到 v5。 */
    val MIGRATION_3_5 = object : Migration(3, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            rebuildCoursesForV5(db)
        }
    }

    /**
     * 非发布历史的 v4 SQL 兼容迁移。
     *
     * 不能使用 ALTER TABLE ... DEFAULT：Room v5 的实体 schema 中这些列没有
     * 默认值。重建表可确保迁移后的实际 DDL 与 v5 schema 完全一致。
     */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            rebuildCoursesForV5(db)
        }
    }

    /** 已发布 v5 到生产 Profile v6 的无损迁移。 */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(CREATE_TIMETABLE_PROFILES_V6_SQL)
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_timetable_profiles_uuid` " +
                    "ON `timetable_profiles` (`uuid`)",
            )
            db.execSQL(
                """
                INSERT INTO `timetable_profiles` (
                    `uuid`, `name`, `activeSemesterId`, `lastUsedAt`, `sortOrder`, `archived`
                ) VALUES (
                    lower(hex(randomblob(4))) || '-' ||
                    lower(hex(randomblob(2))) || '-4' ||
                    substr(lower(hex(randomblob(2))), 2) || '-' ||
                    substr('89ab', abs(random()) % 4 + 1, 1) ||
                    substr(lower(hex(randomblob(2))), 2) || '-' ||
                    lower(hex(randomblob(6))),
                    '默认课表',
                    COALESCE(
                        (SELECT MIN(`id`) FROM `semesters` WHERE `isCurrent` = 1),
                        (SELECT MIN(`id`) FROM `semesters`)
                    ),
                    0, 0, 0
                )
                """.trimIndent(),
            )

            db.execSQL("DROP TABLE IF EXISTS `semesters_v6_new`")
            db.execSQL(CREATE_SEMESTERS_V6_SQL)
            db.execSQL(
                """
                INSERT INTO `semesters_v6_new` (`id`, `profileId`, `name`, `startDate`, `weekCount`)
                SELECT
                    `id`,
                    (SELECT `id` FROM `timetable_profiles` ORDER BY `id` LIMIT 1),
                    `name`, `startDate`, `weekCount`
                FROM `semesters`
                """.trimIndent(),
            )
            db.execSQL("DROP TABLE `semesters`")
            db.execSQL("ALTER TABLE `semesters_v6_new` RENAME TO `semesters`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_semesters_profileId` ON `semesters` (`profileId`)",
            )

            db.execSQL(CREATE_SYNC_SOURCE_BINDINGS_V6_SQL)
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sync_source_bindings_profileId` " +
                    "ON `sync_source_bindings` (`profileId`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_source_bindings_semesterId` " +
                    "ON `sync_source_bindings` (`semesterId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_courses_originId` ON `courses` (`originId`)",
            )
        }
    }

    /**
     * v6 → v7：课程表业务键去重 + 唯一索引。
     *
     * 背景：解析器退化成「同一门课抓两份」时，导入路径 id = 0L + AUTOINCREMENT 让
     * OnConflictStrategy.REPLACE 事实等价 INSERT，重复行长期累积。此迁移一次性清掉存量重复
     * （每组业务键只留 MIN(id)），并建唯一索引把后续重复挡在库外。
     * 业务键纳入 originId / isModified，避免误删调课拆分出的记录。
     */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // v3/v4→v5 曾把每条普通课程写成 originId=id，导致历史重复因 originId 不同
            // 无法命中下方业务键。只归零没有 sibling 引用的孤立 self-origin 行；被其他
            // 调课片段引用的锚点继续保留家族 token，避免拆散真实调课记录。
            db.execSQL(
                """
                UPDATE `courses`
                SET `originId` = 0
                WHERE `isModified` = 0
                  AND `originId` = `id`
                  AND NOT EXISTS (
                      SELECT 1 FROM `courses` AS `sibling`
                      WHERE `sibling`.`originId` = `courses`.`id`
                        AND `sibling`.`id` <> `courses`.`id`
                  )
                """.trimIndent(),
            )
            db.execSQL(
                """
                DELETE FROM `courses`
                WHERE `id` NOT IN (
                    SELECT MIN(`id`) FROM `courses`
                    GROUP BY `semesterId`, `name`, `dayOfWeek`, `startSection`, `duration`,
                             `startWeek`, `endWeek`, `weekType`, `originId`, `isModified`
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_courses_dedupe` ON `courses` " +
                    "(`semesterId`, `name`, `dayOfWeek`, `startSection`, `duration`, " +
                    "`startWeek`, `endWeek`, `weekType`, `originId`, `isModified`)",
            )
        }
    }

    /** 跳过 v7 的有损迁移。仅收敛完全相同且没有调课关联的普通课副本。 */
    val MIGRATION_6_8 = object : Migration(6, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                DELETE FROM `courses`
                WHERE `id` IN (
                    SELECT candidate.`id`
                    FROM `courses` AS candidate
                    WHERE ${ordinaryUnreferenced("candidate")}
                    EXCEPT
                    SELECT MIN(original.`id`)
                    FROM `courses` AS original
                    WHERE ${ordinaryUnreferenced("original")}
                    GROUP BY original.`semesterId`, original.`name`, original.`teacher`,
                        original.`location`, original.`dayOfWeek`, original.`startSection`,
                        original.`duration`, original.`startWeek`, original.`endWeek`,
                        original.`weekType`, original.`color`, original.`note`
                )
                """.trimIndent(),
            )
            upgradeCourseCalendarToV8(db)
        }
    }

    /** 已经存进 v7 的数据原样保留，旧版丢失的记录可通过旧备份找回。 */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP INDEX IF EXISTS `index_courses_dedupe`")
            upgradeCourseCalendarToV8(db)
        }
    }

    /** 保留业务表结构，仅加入作用域修订和可继续处理的变更。 */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            ScheduleChangeTracking.migrateFromV8(db)
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS shared_import_receipts (
                    packageId TEXT NOT NULL, targetKey TEXT NOT NULL, payloadSha256 TEXT NOT NULL,
                    batchId TEXT NOT NULL, profileUuid TEXT NOT NULL, semesterId INTEGER NOT NULL,
                    addedCourseCount INTEGER NOT NULL, removedCourseCount INTEGER NOT NULL,
                    generation TEXT NOT NULL, revision INTEGER NOT NULL, requestDigest TEXT NOT NULL, commitToken TEXT NOT NULL,
                    PRIMARY KEY(packageId, targetKey),
                    FOREIGN KEY(batchId) REFERENCES import_batches(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
            """.trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_shared_import_receipts_batchId ON shared_import_receipts(batchId)")
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS edu_sync_sources (
                    sourceBindingId TEXT NOT NULL PRIMARY KEY, profileUuid TEXT NOT NULL, semesterId INTEGER NOT NULL,
                    restoreEpoch TEXT NOT NULL, credentialGeneration TEXT, remoteTermKey TEXT NOT NULL, baseline TEXT NOT NULL,
                    FOREIGN KEY(sourceBindingId) REFERENCES sync_source_bindings(sourceBindingId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
            """.trimIndent())
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS edu_sync_runs (
                    id TEXT NOT NULL PRIMARY KEY, sourceBindingId TEXT NOT NULL, profileUuid TEXT NOT NULL,
                    semesterId INTEGER NOT NULL, state TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                    mode TEXT NOT NULL, provider TEXT NOT NULL, credentialGeneration TEXT, restoreEpoch TEXT NOT NULL,
                    revision INTEGER NOT NULL, remoteTermKey TEXT, appliedCount INTEGER NOT NULL, reviewCount INTEGER NOT NULL,
                    committedRevision INTEGER, invalidation TEXT, reviewJson TEXT
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS index_edu_sync_runs_sourceBindingId_createdAt ON edu_sync_runs(sourceBindingId, createdAt)")
            installEduSyncBindingCleanup(db)
        }
    }

    /**
     * v9 与 v10 表结构相同，升级保留课程原始行及其 ID。
     * Room 迁移无法读取 DataStore 中按课程 ID 保存的简称。历史副本可带有更完整的地点，
     * 也可能参与导入撤销，因此交给能读取保护信息的课次投影按既有规则去重。
     */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) = Unit
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_3_5,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_8,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
    )

    private fun ordinaryUnreferenced(alias: String): String =
        """
        $alias.`isModified` = 0
        AND $alias.`originId` IN (0, $alias.`id`)
        AND NOT EXISTS (
            SELECT 1 FROM `courses` AS sibling
            WHERE sibling.`originId` = $alias.`id` AND sibling.`id` <> $alias.`id`
        )
        """.trimIndent()

    private fun upgradeCourseCalendarToV8(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `courses` ADD COLUMN `locallyEdited` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `course_calendar_policies` (
                `semesterId` INTEGER NOT NULL, `payload` TEXT NOT NULL,
                PRIMARY KEY(`semesterId`),
                FOREIGN KEY(`semesterId`) REFERENCES `semesters`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `import_batches` (
                `id` TEXT NOT NULL, `semesterId` INTEGER NOT NULL, `payload` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`semesterId`) REFERENCES `semesters`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_import_batches_semesterId` ON `import_batches` (`semesterId`)")
    }

    private fun rebuildCoursesForV5(db: SupportSQLiteDatabase) {
        val historicalSequence = readSequenceHighWater(db)
        val historicalMaximumId = readMaximumCourseId(db)
        val sequenceHighWater = listOfNotNull(historicalSequence, historicalMaximumId).maxOrNull()

        db.execSQL("DROP TABLE IF EXISTS `courses_v5_new`")
        db.execSQL(CREATE_COURSES_V5_SQL)
        db.execSQL(
            """
            INSERT INTO `courses_v5_new` (
                `id`, `semesterId`, `name`, `teacher`, `location`, `dayOfWeek`,
                `startSection`, `duration`, `startWeek`, `endWeek`, `weekType`, `color`,
                `isModified`, `note`, `originId`
            )
            SELECT
                `id`, `semesterId`, `name`, `teacher`, `location`, `dayOfWeek`,
                `startSection`, `duration`, `startWeek`, `endWeek`, `weekType`, `color`,
                0, '', `id`
            FROM `courses`
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE `courses`")
        db.execSQL("ALTER TABLE `courses_v5_new` RENAME TO `courses`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_courses_semesterId` ON `courses` (`semesterId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_courses_dayOfWeek` ON `courses` (`dayOfWeek`)")
        sequenceHighWater?.let { restoreSequenceHighWater(db, it) }
    }

    private fun readSequenceHighWater(db: SupportSQLiteDatabase): Long? {
        if (!hasTable(db, SQLITE_SEQUENCE_TABLE)) return null
        return db.query(
            "SELECT `seq` FROM `sqlite_sequence` WHERE `name` = ?",
            arrayOf(COURSES_TABLE),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    private fun readMaximumCourseId(db: SupportSQLiteDatabase): Long? =
        db.query("SELECT MAX(`id`) FROM `courses`").use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }

    private fun restoreSequenceHighWater(db: SupportSQLiteDatabase, sequenceHighWater: Long) {
        if (!hasTable(db, SQLITE_SEQUENCE_TABLE)) return

        db.execSQL(
            "UPDATE `sqlite_sequence` SET `seq` = ? WHERE `name` = ?",
            arrayOf<Any>(sequenceHighWater, COURSES_TABLE),
        )
        db.execSQL(
            """
            INSERT INTO `sqlite_sequence` (`name`, `seq`)
            SELECT ?, ?
            WHERE NOT EXISTS (
                SELECT 1 FROM `sqlite_sequence` WHERE `name` = ?
            )
            """.trimIndent(),
            arrayOf<Any>(COURSES_TABLE, sequenceHighWater, COURSES_TABLE),
        )
    }

    private fun hasTable(db: SupportSQLiteDatabase, tableName: String): Boolean =
        db.query(
            "SELECT 1 FROM `sqlite_master` WHERE `type` = 'table' AND `name` = ?",
            arrayOf(tableName),
        ).use { it.moveToFirst() }

    private const val COURSES_TABLE = "courses"
    private const val SQLITE_SEQUENCE_TABLE = "sqlite_sequence"

    private const val CREATE_COURSES_V5_SQL = """
        CREATE TABLE `courses_v5_new` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `semesterId` INTEGER NOT NULL,
            `name` TEXT NOT NULL,
            `teacher` TEXT NOT NULL,
            `location` TEXT NOT NULL,
            `dayOfWeek` INTEGER NOT NULL,
            `startSection` INTEGER NOT NULL,
            `duration` INTEGER NOT NULL,
            `startWeek` INTEGER NOT NULL,
            `endWeek` INTEGER NOT NULL,
            `weekType` INTEGER NOT NULL,
            `color` TEXT NOT NULL,
            `isModified` INTEGER NOT NULL,
            `note` TEXT NOT NULL,
            `originId` INTEGER NOT NULL
        )
    """

    private const val CREATE_TIMETABLE_PROFILES_V6_SQL = """
        CREATE TABLE IF NOT EXISTS `timetable_profiles` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `uuid` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `activeSemesterId` INTEGER,
            `lastUsedAt` INTEGER NOT NULL,
            `sortOrder` INTEGER NOT NULL,
            `archived` INTEGER NOT NULL
        )
    """

    private const val CREATE_SEMESTERS_V6_SQL = """
        CREATE TABLE `semesters_v6_new` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `profileId` INTEGER NOT NULL,
            `name` TEXT NOT NULL,
            `startDate` INTEGER NOT NULL,
            `weekCount` INTEGER NOT NULL,
            FOREIGN KEY(`profileId`) REFERENCES `timetable_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
    """

    private const val CREATE_SYNC_SOURCE_BINDINGS_V6_SQL = """
        CREATE TABLE IF NOT EXISTS `sync_source_bindings` (
            `sourceBindingId` TEXT NOT NULL,
            `profileId` INTEGER NOT NULL,
            `semesterId` INTEGER NOT NULL,
            `provider` TEXT NOT NULL,
            `createdAt` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            PRIMARY KEY(`sourceBindingId`),
            FOREIGN KEY(`profileId`) REFERENCES `timetable_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`semesterId`) REFERENCES `semesters`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
    """
}
