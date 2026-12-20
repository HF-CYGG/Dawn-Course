package com.dawncourse.core.data.organization

import android.content.Context
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.organization.OrganizationAssignment
import com.dawncourse.core.domain.organization.OrganizationAvailability
import com.dawncourse.core.domain.organization.OrganizationDevice
import com.dawncourse.core.domain.organization.OrganizationException
import com.dawncourse.core.domain.organization.OrganizationFailure
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationInvite
import com.dawncourse.core.domain.organization.OrganizationInvitePage
import com.dawncourse.core.domain.organization.OrganizationPlan
import com.dawncourse.core.domain.organization.OrganizationRepository
import com.dawncourse.core.domain.organization.OrganizationResponse
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.domain.organization.OrganizationRoster
import com.dawncourse.core.domain.organization.OrganizationSchedule
import com.dawncourse.core.domain.organization.OrganizationScheduleLimits
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.domain.organization.OrganizationSummary
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 独立于课表、备份、后台管理员及教务凭据入口。 */
@Singleton
class OrganizationRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    configuredEndpoint: Optional<OrganizationEndpoint>,
) : OrganizationRepository {
    private val endpoint = configuredEndpoint.orElseGet { OrganizationEndpoint(null) }
    override val endpointConfigured: Boolean get() = endpoint.configured
    private val identityLock = Mutex()
    private val transport by lazy { OrganizationTransport(endpoint) }
    private val identities by lazy {
        val origin = endpoint.origin ?: throw OrganizationException(OrganizationFailure.ENDPOINT_UNCONFIGURED)
        OrganizationIdentityStore(context, origin.toString())
    }

    override suspend fun currentDevice(): OrganizationDevice? = secured {
        val record = identities.read()
        record.device?.takeIf { record.token != null && it.expiresAt > Instant.now() && record.pending == null }
    }

    override suspend fun bootstrap(): OrganizationDevice = secured {
        val record = identities.read()
        if (record.pending?.action == IdentityAction.RECOVER || record.device != null) {
            return@secured record.device?.takeIf {
                record.pending == null && record.token != null && it.expiresAt > Instant.now()
            } ?: throw OrganizationException(OrganizationFailure.UNAUTHENTICATED)
        }
        val request = record.pending ?: IdentityMaterials(
            IdentityAction.BOOTSTRAP, generateOrganizationSecret(), generateOrganizationSecret(),
        )
        exchange(record, request)
    }

    override suspend fun recover(code: String?): OrganizationDevice = secured {
        val record = identities.read()
        val pending = record.pending?.takeIf { it.action == IdentityAction.RECOVER }
        val requested = code?.trim()?.takeIf(String::isNotEmpty)
        if (pending != null && requested != null && pending.usedRecovery != requested) {
            throw OrganizationException(OrganizationFailure.IDEMPOTENCY_CONFLICT)
        }
        val recovery = pending?.usedRecovery ?: requested ?: record.recovery
            ?: throw OrganizationException(OrganizationFailure.UNAUTHENTICATED)
        val request = pending ?: IdentityMaterials(
            IdentityAction.RECOVER, generateOrganizationSecret(), generateOrganizationSecret(), checkedSecret(recovery),
        )
        exchange(record, request)
    }

    override suspend fun recoveryCode(): String? = secured { identities.read().recovery }

    override suspend fun signOut(): Unit = secured {
        val record = identities.read()
        check(record.pending == null)
        if (record.token != null) {
            try {
                transport.request("DELETE", listOf("identity", "session"), token = record.token)
            } catch (failure: OrganizationException) {
                if (failure.failure != OrganizationFailure.UNAUTHENTICATED) throw failure
            }
        }
        identities.write(OrganizationSecrets(device = record.device, recovery = record.recovery))
    }

    private suspend fun exchange(previous: OrganizationSecrets, request: IdentityMaterials): OrganizationDevice {
        // 写入准备恢复的请求后才联网，响应丢失或进程退出会保留原来的材料。
        identities.write(OrganizationSecrets(previous.device, previous.token, previous.recovery, request))
        val data = body {
            addProperty("sessionToken", request.token)
            if (request.action == IdentityAction.BOOTSTRAP) {
                addProperty("recoveryCode", request.nextRecovery)
            } else {
                addProperty("recoveryCode", requireNotNull(request.usedRecovery))
                addProperty("nextRecoveryCode", request.nextRecovery)
            }
        }
        val path = if (request.action == IdentityAction.BOOTSTRAP) "bootstrap" else "recover"
        val receipt = try {
            wire { OrganizationWire.device(transport.request("POST", listOf("identity", path), data)) }
        } catch (failure: OrganizationException) {
            if (failure.failure in setOf(OrganizationFailure.UNAUTHENTICATED, OrganizationFailure.INVALID_INPUT,
                    OrganizationFailure.IDEMPOTENCY_CONFLICT)
            ) identities.write(OrganizationSecrets(previous.device, previous.token, previous.recovery))
            throw failure
        }
        identities.write(OrganizationSecrets(receipt, request.token, request.nextRecovery))
        return receipt
    }

    override suspend fun organizations(): List<OrganizationSummary> =
        read(OrganizationWire::organizations)

    override suspend fun create(name: String, displayName: String, intent: OrganizationId): OrganizationSummary =
        mutate("POST", emptyList(), intent, body {
            addProperty("name", label(name))
            addProperty("displayName", label(displayName))
        }, OrganizationWire::organization)

    override suspend fun join(code: String, displayName: String, intent: OrganizationId): OrganizationSummary {
        val id = mutate("POST", listOf("join"), intent, body {
            addProperty("inviteCode", checkedSecret(code.trim()))
            addProperty("displayName", label(displayName))
        }) { OrganizationId(it.asJsonObject.get("orgId").asString) }
        return organization(id)
    }

    override suspend fun organization(id: OrganizationId): OrganizationSummary =
        read(OrganizationWire::organization, id.value)

    override suspend fun roster(id: OrganizationId): OrganizationRoster =
        read(OrganizationWire::roster, id.value, "roster")

    override suspend fun invite(id: OrganizationId, role: OrganizationRole, expiresAt: Instant, maxUses: Int,
        invitation: String, intent: OrganizationId,
    ) {
        require(role != OrganizationRole.OWNER && maxUses in 1..100 && expiresAt > Instant.now())
        mutate("POST", listOf(id.value, "invites"), intent, body {
            addProperty("inviteCode", checkedSecret(invitation))
            addProperty("role", role.name)
            addProperty("expiresAt", time(expiresAt))
            addProperty("maxUses", maxUses)
        }) { }
    }

    override suspend fun invites(id: OrganizationId, cursor: String?): OrganizationInvitePage = authenticated { token ->
        wire { OrganizationWire.invites(transport.request("GET", listOf(id.value, "invites"), token = token, inviteCursor = cursor)) }
    }

    override suspend fun inviteDetails(id: OrganizationId, invite: OrganizationId): OrganizationInvite =
        read(OrganizationWire::invite, id.value, "invites", invite.value)

    override suspend fun revokeInvite(id: OrganizationId, invite: OrganizationId, expectedVersion: Int,
        intent: OrganizationId): OrganizationInvite = mutate(
        "DELETE", listOf(id.value, "invites", invite.value), intent, expected(expectedVersion), OrganizationWire::invite,
    )

    override suspend fun availability(id: OrganizationId): OrganizationAvailability =
        read(OrganizationWire::grant, id.value, "availability")

    override suspend fun shareAvailability(id: OrganizationId, grant: OrganizationGrant, intent: OrganizationId): OrganizationGrant {
        require(grant.version >= 0 && grant.busy.size <= 2048 && grant.unknown.size <= 2048)
        require(grant.coverage.end > Instant.now() && Duration.between(grant.coverage.start, grant.coverage.end).toDays() <= 93)
        mutate("PUT", listOf(id.value, "availability"), intent, body {
            addSpan(grant.coverage)
            addProperty("expiresAt", time(grant.expiresAt))
            add("busy", periods(grant.busy))
            add("unknown", periods(grant.unknown))
            addProperty("expectedVersion", grant.version)
        }) { }
        return availability(id).grant ?: throw OrganizationException(OrganizationFailure.VERSION_CONFLICT)
    }

    override suspend fun revokeAvailability(id: OrganizationId, expectedVersion: Int, intent: OrganizationId) {
        mutate("DELETE", listOf(id.value, "availability"), intent, body { addProperty("expectedVersion", expectedVersion.also { require(it >= 0) }) }) { }
    }

    override suspend fun schedules(id: OrganizationId): List<OrganizationSchedule> =
        read(OrganizationWire::schedules, id.value, "schedules")

    override suspend fun schedule(id: OrganizationId, schedule: OrganizationId): OrganizationSchedule =
        read(OrganizationWire::schedule, id.value, "schedules", schedule.value)

    override suspend fun saveSchedule(id: OrganizationId, schedule: OrganizationId?, name: String, slots: List<OrganizationSlot>,
        expectedVersion: Int?, intent: OrganizationId, constraints: OrganizationScheduleLimits?,
    ): OrganizationSchedule {
        require(slots.size in 1..80 && slots.distinctBy { it.id }.size == slots.size)
        require((schedule == null) == (expectedVersion == null))
        val path = listOfNotNull(id.value, "schedules", schedule?.value)
        return mutate(if (schedule == null) "POST" else "PATCH", path, intent, body {
            addProperty("name", label(name))
            add("slots", JsonArray().also { array ->
                slots.forEach { slot ->
                    require(slot.requiredCount in 1..10 && slot.requiredTagIds.size <= 16)
                    array.add(body {
                        addSpan(slot.interval)
                        addProperty("id", slot.id.value)
                        add("departmentId", slot.departmentId?.let { com.google.gson.JsonPrimitive(it.value) } ?: JsonNull.INSTANCE)
                        add("requiredTagIds", JsonArray().also { ids -> slot.requiredTagIds.sortedBy { it.value }.forEach { ids.add(it.value) } })
                        addProperty("requiredCount", slot.requiredCount)
                    })
                }
            })
            expectedVersion?.let { addProperty("expectedVersion", version(it)) }
            if (constraints != null) add("constraints", body {
                constraints.maxWorkMinutesPerMember?.let { addProperty("maxWorkMinutesPerMember", it) }
                constraints.minGapMinutes?.let { addProperty("minGapMinutes", it) }
            })
        }, OrganizationWire::schedule)
    }

    override suspend fun solve(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, intent: OrganizationId): OrganizationPlan =
        mutate("POST", action(id, schedule, "solve"), intent, expected(expectedVersion), OrganizationWire::plan)

    override suspend fun review(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int,
        assignments: List<OrganizationAssignment>, intent: OrganizationId,
    ): OrganizationSchedule {
        require(assignments.size <= 800 && assignments.distinct().size == assignments.size)
        return mutate("POST", action(id, schedule, "review"), intent, expected(expectedVersion).apply {
            add("assignments", JsonArray().also { array ->
                assignments.forEach { assignment -> array.add(body {
                    addProperty("slotId", assignment.slotId.value)
                    addProperty("memberId", assignment.memberId.value)
                }) }
            })
        }, OrganizationWire::schedule)
    }

    override suspend fun publish(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, intent: OrganizationId): OrganizationSchedule =
        mutate("POST", action(id, schedule, "publish"), intent, expected(expectedVersion).apply {
            addProperty("confirm", true)
        }, OrganizationWire::schedule)

    override suspend fun respond(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, slot: OrganizationId,
        response: OrganizationResponse, intent: OrganizationId,
    ): OrganizationSchedule {
        mutate("PATCH", action(id, schedule, "response"), intent, expected(expectedVersion).apply {
            addProperty("slotId", slot.value)
            addProperty("status", response.name)
        }) { }
        return schedule(id, schedule)
    }

    private suspend fun <T> read(decode: (JsonElement) -> T, vararg path: String): T =
        authenticated { token -> wire { decode(transport.request("GET", path.toList(), token = token)) } }

    private suspend fun <T> mutate(
        method: String, path: List<String>, intent: OrganizationId, payload: JsonObject, decode: (JsonElement) -> T,
    ): T = authenticated { token -> wire { decode(transport.request(method, path, payload, token, intent)) } }

    private suspend fun <T> authenticated(operation: suspend (String) -> T): T = secured {
        val identity = identities.read()
        val token = identity.token?.takeIf {
            identity.pending == null && identity.device?.expiresAt?.let { it > Instant.now() } == true
        } ?: throw OrganizationException(OrganizationFailure.UNAUTHENTICATED)
        operation(token)
    }

    private suspend fun <T> secured(operation: suspend () -> T): T = withContext(Dispatchers.IO) {
        identityLock.withLock { operation() }
    }

    /** 服务端格式错误不携带原响应，保持错误边界可本地化。 */
    private inline fun <T> wire(parse: () -> T): T = try {
        parse()
    } catch (bad: RuntimeException) {
        if (bad is OrganizationException || bad is kotlinx.coroutines.CancellationException) throw bad
        throw OrganizationException(OrganizationFailure.PROTOCOL)
    }

    private fun action(org: OrganizationId, schedule: OrganizationId, command: String) =
        listOf(org.value, "schedules", schedule.value, command)

    private fun expected(value: Int): JsonObject = body { addProperty("expectedVersion", version(value)) }

    private fun version(value: Int): Int = value.also { require(it in 1..2_147_483_646) }

    private fun label(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl))
    }

    private fun time(value: Instant): String = value.truncatedTo(ChronoUnit.MILLIS).toString()

    private fun periods(values: List<AvailabilityInterval>): JsonArray =
        JsonArray().also { array -> values.forEach { value -> array.add(body { addSpan(value) }) } }

    private fun JsonObject.addSpan(interval: AvailabilityInterval) {
        require(interval.start.truncatedTo(ChronoUnit.MILLIS) < interval.end.truncatedTo(ChronoUnit.MILLIS))
        addProperty("startAt", time(interval.start))
        addProperty("endAt", time(interval.end))
    }

    private fun checkedSecret(value: String): String {
        if (!SECRET.matches(value)) throw OrganizationException(OrganizationFailure.INVALID_INPUT)
        val decoded = Base64.getUrlDecoder().decode(value)
        try {
            if (decoded.size != 32 || Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) != value) {
                throw OrganizationException(OrganizationFailure.INVALID_INPUT)
            }
            return value
        } finally {
            decoded.fill(0)
        }
    }

    private inline fun body(fields: JsonObject.() -> Unit) = JsonObject().apply(fields)

    private companion object { val SECRET = Regex("[A-Za-z0-9_-]{43}") }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class OrganizationDataModule {
    @Binds
    abstract fun bindOrganizationRepository(implementation: OrganizationRepositoryImpl): OrganizationRepository

    @BindsOptionalOf
    abstract fun configuredOrganizationEndpoint(): OrganizationEndpoint
}
