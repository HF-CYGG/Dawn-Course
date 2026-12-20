package com.dawncourse.core.data.organization

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.organization.OrganizationAssignment
import com.dawncourse.core.domain.organization.OrganizationAvailability
import com.dawncourse.core.domain.organization.OrganizationConflict
import com.dawncourse.core.domain.organization.OrganizationConflictReason
import com.dawncourse.core.domain.organization.OrganizationDevice
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationInvite
import com.dawncourse.core.domain.organization.OrganizationInvitePage
import com.dawncourse.core.domain.organization.OrganizationLabel
import com.dawncourse.core.domain.organization.OrganizationMember
import com.dawncourse.core.domain.organization.OrganizationPlan
import com.dawncourse.core.domain.organization.OrganizationResponse
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationRoster
import com.dawncourse.core.domain.organization.OrganizationSchedule
import com.dawncourse.core.domain.organization.OrganizationScheduleLimits
import com.dawncourse.core.domain.organization.OrganizationScheduleState
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.domain.organization.OrganizationSlotCandidates
import com.dawncourse.core.domain.organization.OrganizationSummary
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.time.Instant

/** 明确映射隔离的组织线协议。没有反射字段和可误入课表字段的通用 Map。 */
internal object OrganizationWire {
    fun device(input: JsonElement): OrganizationDevice = input.asJsonObject.let {
        OrganizationDevice(it.id("deviceId"), it.time("expiresAt"))
    }

    fun organizations(input: JsonElement): List<OrganizationSummary> =
        input.asJsonObject.array("organizations", 500, ::organization)

    fun organization(input: JsonElement): OrganizationSummary = input.asJsonObject.let {
        val member = it.get("member")?.takeUnless(JsonElement::isJsonNull)?.asJsonObject
        OrganizationSummary(
            id = it.id("id"),
            name = it.label("name"),
            version = it.count("version", minimum = 1),
            role = OrganizationRole.valueOf(if (member == null) it.text("role") else member.text("role")),
            memberId = if (member == null) it.id("memberId") else member.id("id"),
        )
    }

    fun roster(input: JsonElement): OrganizationRoster = input.asJsonObject.let {
        OrganizationRoster(
            departments = it.array("departments", 200, ::label),
            tags = it.array("tags", 200, ::label),
            members = it.array("members", 100, ::member),
        )
    }

    fun invites(input: JsonElement): OrganizationInvitePage = input.asJsonObject.let {
        val cursor = it.get("nextCursor")?.takeUnless(JsonElement::isJsonNull)?.asJsonPrimitive?.let { token ->
            check(token.isString && token.asString.matches(BASE64_URL))
            token.asString
        }
        OrganizationInvitePage(it.array("invites", 100, ::invite), cursor)
    }

    fun invite(input: JsonElement): OrganizationInvite = input.asJsonObject.let {
        val maxUses = it.count("maxUses", minimum = 1, maximum = 100)
        val revoked = it.getAsJsonPrimitive("revoked")
        val role = OrganizationRole.valueOf(it.text("role"))
        require(revoked.isBoolean && role != OrganizationRole.OWNER)
        OrganizationInvite(it.id("id"), role, it.time("expiresAt"), maxUses,
            it.count("remainingUses", maximum = maxUses), revoked.asBoolean, it.count("version", minimum = 1))
    }

    fun grant(input: JsonElement): OrganizationAvailability = input.asJsonObject.let {
        val version = it.count("version")
        val grant = it.get("grant")?.takeUnless(JsonElement::isJsonNull)?.asJsonObject?.let { data ->
            val coverage = span(data)
            val busy = data.array("busy", 2048) { item -> span(item.asJsonObject) }
            val unknown = data.array("unknown", 2048) { item -> span(item.asJsonObject) }
            check((busy + unknown).all { range -> range.intersection(coverage) == range })
            OrganizationGrant(coverage, data.time("expiresAt"), busy, unknown, version)
        }
        OrganizationAvailability(version, grant)
    }

    fun schedules(input: JsonElement): List<OrganizationSchedule> =
        input.asJsonObject.array("schedules", 100, ::schedule)

    fun schedule(input: JsonElement): OrganizationSchedule = input.asJsonObject.let { row ->
        val gaps = row.optionalArray("gaps", 80) {
            it.asJsonObject.id("slotId") to it.asJsonObject.count("missing", minimum = 1, maximum = 10)
        }.toMap()
        val alternatives = row.optionalArray("alternatives", 80) { alternative ->
            val item = alternative.asJsonObject
            item.id("slotId") to item.array("memberIds", 100) { id -> OrganizationId(id.asString) }
        }.toMap()
        val slots = row.optionalArray("slots", 80, ::slot)
        OrganizationSchedule(
            id = row.id("id"),
            name = row.label("name"),
            version = row.count("version", minimum = 1),
            state = OrganizationScheduleState.valueOf(row.text("state")),
            slots = slots,
            assignments = row.optionalArray("assignments", 800, ::assignment),
            candidates = (gaps.keys + alternatives.keys).map { id ->
                OrganizationSlotCandidates(id, alternatives[id].orEmpty(), gaps[id] ?: 0)
            },
            responses = row.optionalArray("responses", 800) {
                assignment(it) to OrganizationResponse.valueOf(it.asJsonObject.text("status"))
            }.toMap(),
            conflicts = row.optionalArray("conflicts", 800) {
                OrganizationConflict(assignment(it), OrganizationConflictReason.valueOf(it.asJsonObject.text("reason")))
            },
            constraints = row.getAsJsonObject("constraints")?.let {
                OrganizationScheduleLimits(
                    it.takeIf { fields -> fields.has("maxWorkMinutesPerMember") }?.count("maxWorkMinutesPerMember", 1, 133_920),
                    it.takeIf { fields -> fields.has("minGapMinutes") }?.count("minGapMinutes", 0, 1_440),
                )
            } ?: OrganizationScheduleLimits(),
        )
    }

    fun plan(input: JsonElement): OrganizationPlan = input.asJsonObject.let {
        val engine = it.text("engine")
        val optimal = it.get("optimal").asBoolean
        check(engine == "deterministic-greedy" && !optimal)
        OrganizationPlan(schedule(input), engine, optimal)
    }

    private fun label(input: JsonElement): OrganizationLabel = input.asJsonObject.let {
        OrganizationLabel(it.id("id"), it.label("name"))
    }

    private fun member(input: JsonElement): OrganizationMember = input.asJsonObject.let {
        OrganizationMember(
            it.id("id"), it.label("displayName"), OrganizationRole.valueOf(it.text("role")),
            it.get("departmentId")?.takeUnless(JsonElement::isJsonNull)?.let { id -> OrganizationId(id.asString) },
            it.array("tagIds", 32) { id -> OrganizationId(id.asString) }.toSet(),
        )
    }

    private fun slot(input: JsonElement): OrganizationSlot = input.asJsonObject.let {
        OrganizationSlot(
            it.id("id"), span(it),
            it.get("departmentId")?.takeUnless(JsonElement::isJsonNull)?.let { id -> OrganizationId(id.asString) },
            it.array("requiredTagIds", 16) { id -> OrganizationId(id.asString) }.toSet(),
            it.count("requiredCount", minimum = 1, maximum = 10),
        )
    }

    private fun span(input: JsonObject): AvailabilityInterval =
        AvailabilityInterval(input.time("startAt"), input.time("endAt"))

    private fun assignment(input: JsonElement): OrganizationAssignment = input.asJsonObject.let {
        OrganizationAssignment(it.id("slotId"), it.id("memberId"))
    }

    private fun JsonObject.id(name: String): OrganizationId = OrganizationId(text(name))
    private fun JsonObject.label(name: String): String =
        text(name).also { check(it.isNotBlank() && it.length <= 80 && it.none(Char::isISOControl)) }

    private fun JsonObject.text(name: String): String =
        get(name).asJsonPrimitive.also { check(it.isString) }.asString

    private fun JsonObject.time(name: String): Instant {
        val value = text(name)
        check(UTC_TIME.matches(value))
        return Instant.parse(value)
    }

    private fun JsonObject.count(name: String, minimum: Int = 0, maximum: Int = 2_147_483_646): Int {
        val raw = get(name).asJsonPrimitive
        check(raw.isNumber)
        return raw.asString.toInt().also { check(it in minimum..maximum) }
    }

    private fun <T> JsonObject.array(name: String, maximum: Int, decode: (JsonElement) -> T): List<T> =
        getAsJsonArray(name).also { check(it.size() <= maximum) }.map(decode)

    private fun <T> JsonObject.optionalArray(name: String, maximum: Int, decode: (JsonElement) -> T): List<T> =
        if (has(name)) array(name, maximum, decode) else emptyList()

    private val BASE64_URL = Regex("[A-Za-z0-9_-]+")
    private val UTC_TIME = Regex("(?:19|20|21)\\d{2}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,3})?Z")
}
