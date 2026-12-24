package com.dawncourse.core.data.local

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 按 Room 的物理写入记录课表失效，覆盖普通编辑、批量导入、撤销和恢复。
 * 触发器与业务 SQL 共享事务，记录不通过外键依附于被删除的目标。
 */
internal object ScheduleChangeTracking {
    /** Room 新建库时实体表已建立，只需挂上跟踪触发器。 */
    val onCreate = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            installTriggers(db)
            installEduSyncBindingCleanup(db)
        }
    }

    /** 旧学期建立修订零的基线，等待实际变更或显式对账。 */
    fun migrateFromV8(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS schedule_changes (
                profileUuid TEXT NOT NULL, semesterId INTEGER NOT NULL, generation TEXT NOT NULL,
                revision INTEGER NOT NULL, deleted INTEGER NOT NULL, pending INTEGER NOT NULL,
                PRIMARY KEY(profileUuid, semesterId)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS schedule_change_receipts (
                consumer TEXT NOT NULL, profileUuid TEXT NOT NULL, semesterId INTEGER NOT NULL,
                generation TEXT NOT NULL, revision INTEGER NOT NULL,
                PRIMARY KEY(consumer, profileUuid, semesterId)
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO schedule_changes(profileUuid, semesterId, generation, revision, deleted, pending)
            SELECT p.uuid, s.id, lower(hex(randomblob(16))), 0, 0, 0
            FROM semesters AS s JOIN timetable_profiles AS p ON p.id = s.profileId
        """.trimIndent())
        installTriggers(db)
    }

    private fun installTriggers(db: SupportSQLiteDatabase) {
        for (table in listOf("courses", "course_calendar_policies")) {
            db.trigger(table, "AFTER INSERT", record(semesters("s.id = NEW.semesterId")))
            db.trigger(table, "AFTER UPDATE", record(semesters("s.id IN (OLD.semesterId, NEW.semesterId)")))
            db.trigger(table, "AFTER DELETE", record(semesters("s.id = OLD.semesterId")))
        }
        db.trigger("semesters", "AFTER INSERT", record(semesters("s.id = NEW.id"), newGeneration = true))
        // 主键或归属改变时先给旧作用域留记录，再跟踪新作用域。
        db.trigger("semesters", "BEFORE UPDATE", record(semesters("s.id = OLD.id"), deleted = true),
            "OLD.id != NEW.id OR OLD.profileId != NEW.profileId")
        db.trigger("semesters", "AFTER UPDATE", record(semesters("s.id = NEW.id")))
        db.trigger("semesters", "BEFORE DELETE", record(semesters("s.id = OLD.id"), deleted = true))
        // 级联开始前仍能通过旧 Profile 定位其学期。级联中的学期触发器没有父行时不会覆盖删除记录。
        db.trigger("timetable_profiles", "BEFORE DELETE", record(semesters("p.id = OLD.id"), deleted = true))
    }

    /** 触发器表达式来自本文件常量，保留学期与课表的精确归属。 */
    private fun semesters(predicate: String): String = """
        SELECT p.uuid AS uuid, s.id AS semesterId
        FROM semesters AS s JOIN timetable_profiles AS p ON p.id = s.profileId
        WHERE $predicate
    """.trimIndent()

    /** 用条件插入兼容旧 SQLite，并避免受外层 REPLACE/IGNORE 冲突策略影响。 */
    private fun record(scopes: String, deleted: Boolean = false, newGeneration: Boolean = deleted): String {
        val deletedValue = if (deleted) 1 else 0
        val generation = if (newGeneration) "lower(hex(randomblob(16)))" else
            "CASE WHEN deleted = 1 THEN lower(hex(randomblob(16))) ELSE generation END"
        return """
            INSERT INTO schedule_changes (profileUuid, semesterId, generation, revision, deleted, pending)
            SELECT target.uuid, target.semesterId, lower(hex(randomblob(16))), 0, $deletedValue, 1
            FROM ($scopes) AS target WHERE NOT EXISTS (
                SELECT 1 FROM schedule_changes AS tracked
                WHERE tracked.profileUuid = target.uuid AND tracked.semesterId = target.semesterId
            );
            UPDATE schedule_changes SET generation = $generation, revision = revision + 1, deleted = $deletedValue, pending = 1
            WHERE (profileUuid, semesterId) IN ($scopes);
        """.trimIndent()
    }

    private fun SupportSQLiteDatabase.trigger(table: String, action: String, sql: String, condition: String? = null) {
        val triggerName = "schedule_changes_${table}_${action.lowercase(java.util.Locale.ROOT).replace(' ', '_')}"
        val whenClause = condition?.let { "WHEN $it" }.orEmpty()
        execSQL("CREATE TRIGGER $triggerName $action ON $table $whenClause BEGIN $sql END")
    }
}
