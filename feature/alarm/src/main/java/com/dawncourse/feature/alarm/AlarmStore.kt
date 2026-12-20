package com.dawncourse.feature.alarm

import android.util.AtomicFile
import com.dawncourse.core.domain.model.ScheduleScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 凭据保护域内的单文件事务，同时提交闹钟策略、计划和待撤销触发器。 */
internal data class AlarmLedger(
    val profiles: Map<String, AlarmProfile> = emptyMap(),
    val retired: Set<AlarmRef> = emptySet(),
) {
    /** 先保留下次仍需撤销的旧系统身份，再持久化替换结果。 */
    fun replace(uuid: String, next: AlarmProfile?): AlarmLedger {
        val old = profiles[uuid]
        val before = old?.days.orEmpty().filter { it.phase.isScheduled }.mapNotNull { day ->
            old?.let { day.triggerRef(it.scope) }
        }.toSet()
        val after = next?.days.orEmpty().filter { it.phase.isScheduled }.mapNotNull { day ->
            next?.let { day.triggerRef(it.scope) }
        }.toSet()
        val updated = if (next == null) profiles - uuid else profiles + (uuid to next)
        return copy(profiles = updated, retired = (retired + (before - after)) - after)
    }
}

internal class AlarmStore(file: File) {
    private val atomic = AtomicFile(file)

    fun read(): AlarmLedger {
        val content = try {
            atomic.readFully()
        } catch (missing: FileNotFoundException) {
            if (atomic.baseFile.exists()) throw missing
            return AlarmLedger()
        }
        return AlarmLedgerJson.decode(content.toString(UTF_8))
    }

    fun write(ledger: AlarmLedger) {
        val bytes = AlarmLedgerJson.encode(ledger).toByteArray(UTF_8)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            // 显式同步以便在写入失败时保留旧版本。
            stream.fd.sync()
            atomic.finishWrite(stream)
            check(atomic.readFully().contentEquals(bytes)) { "闹钟状态未能提交" }
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}

/** 模块内固定版本。损坏或未知格式停止交付，避免恢复后误响。 */
internal object AlarmLedgerJson {
    fun encode(ledger: AlarmLedger): String = JSONObject()
        .put("version", 1)
        .put("profiles", JSONArray(ledger.profiles.values.map(::encodeProfile)))
        .put("retired", JSONArray(ledger.retired.map(::encodeRef)))
        .toString()

    fun decode(content: String): AlarmLedger {
        val json = JSONObject(content)
        require(json.getInt("version") == 1) { "未知的课程闹钟文件版本" }
        val profiles = json.getJSONArray("profiles").objects(::decodeProfile)
        return AlarmLedger(
            profiles.associateBy { it.scope.profileUuid },
            json.getJSONArray("retired").objects(::decodeRef).toSet(),
        )
    }

    private fun encodeProfile(profile: AlarmProfile): JSONObject = JSONObject().apply {
        put("profile", profile.scope.profileUuid)
        put("semester", profile.scope.semesterId)
        put("zone", profile.zone?.id)
        put("enabled", profile.rule.enabled)
        put("courseMode", profile.rule.courseMode.name)
        put("timeMode", profile.rule.timeMode.name)
        put("earlyBefore", profile.rule.earlyBefore.toString())
        put("fixedTime", profile.rule.fixedTime.toString())
        put("minutesBefore", profile.rule.minutesBefore)
        put("pausedThrough", profile.rule.pausedThrough?.toString())
        put("skipped", JSONArray(profile.skipped.map(LocalDate::toString)))
        put("days", JSONArray(profile.days.map(::encodeDay)))
    }

    private fun decodeProfile(json: JSONObject): AlarmProfile = AlarmProfile(
        scope = ScheduleScope(json.getString("profile"), json.getLong("semester")),
        rule = SmartAlarmRule(
            enabled = json.getBoolean("enabled"),
            courseMode = SmartAlarmCourseMode.valueOf(json.getString("courseMode")),
            timeMode = SmartAlarmTimeMode.valueOf(json.getString("timeMode")),
            earlyBefore = LocalTime.parse(json.getString("earlyBefore")),
            fixedTime = LocalTime.parse(json.getString("fixedTime")),
            minutesBefore = json.getInt("minutesBefore"),
            pausedThrough = json.optional("pausedThrough")?.let(LocalDate::parse),
        ),
        skipped = json.getJSONArray("skipped").let { array ->
            List(array.length()) { LocalDate.parse(array.getString(it)) }.toSet()
        },
        days = json.getJSONArray("days").objects(::decodeDay),
        zone = json.optional("zone")?.let(ZoneId::of),
    )

    private fun encodeDay(day: AlarmDay): JSONObject = JSONObject().apply {
        put("date", day.date.toString())
        put("phase", day.phase.name)
        put("at", day.dueAt?.toString())
        put("token", day.token)
        put("target", day.target?.let {
            JSONObject()
                .put("generation", it.generation)
                .put("occurrence", it.occurrence)
                .put("title", it.title)
                .put("plannedAt", it.plannedAt.toString())
                .put("classStartsAt", it.classStartsAt?.toString())
        })
    }

    private fun decodeDay(json: JSONObject): AlarmDay = AlarmDay(
        date = LocalDate.parse(json.getString("date")),
        phase = AlarmPhase.valueOf(json.getString("phase")),
        target = json.optJSONObject("target")?.let {
            AlarmTarget(
                it.getString("generation"), it.getString("occurrence"), it.getString("title"),
                Instant.parse(it.getString("plannedAt")),
                it.optional("classStartsAt")?.let(Instant::parse),
            )
        },
        dueAt = json.optional("at")?.let(Instant::parse),
        token = json.optional("token"),
    )

    private fun encodeRef(ref: AlarmRef): JSONObject = JSONObject()
        .put("profile", ref.profileUuid)
        .put("rule", ref.ruleId)
        .put("date", ref.date.toString())
        .put("generation", ref.generation)
        .put("token", ref.token)

    private fun decodeRef(json: JSONObject): AlarmRef = AlarmRef(
        json.getString("profile"), json.getString("rule"), LocalDate.parse(json.getString("date")),
        json.getString("generation"), json.getString("token"),
    )

    private fun JSONObject.optional(key: String): String? = if (isNull(key)) null else getString(key)

    private fun <T> JSONArray.objects(decode: (JSONObject) -> T): List<T> =
        List(length()) { index -> decode(getJSONObject(index)) }
}
