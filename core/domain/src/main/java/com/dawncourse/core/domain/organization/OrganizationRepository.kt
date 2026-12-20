package com.dawncourse.core.domain.organization

import java.time.Instant

/** 独立组织会话。调用网络方法之前，界面必须得到用户显式联网操作。 */
interface OrganizationRepository {
    val endpointConfigured: Boolean
    suspend fun currentDevice(): OrganizationDevice?
    suspend fun bootstrap(): OrganizationDevice
    suspend fun recover(code: String?): OrganizationDevice
    suspend fun signOut()
    suspend fun recoveryCode(): String?

    suspend fun organizations(): List<OrganizationSummary>
    suspend fun create(name: String, displayName: String, intent: OrganizationId): OrganizationSummary
    suspend fun join(code: String, displayName: String, intent: OrganizationId): OrganizationSummary
    suspend fun organization(id: OrganizationId): OrganizationSummary
    suspend fun roster(id: OrganizationId): OrganizationRoster

    /** 只在用户交付邀请时给界面返回一次，不在任何快照或持久界面状态中保留。 */
    suspend fun invite(id: OrganizationId, role: OrganizationRole, expiresAt: Instant, maxUses: Int,
        invitation: String, intent: OrganizationId)
    suspend fun invites(id: OrganizationId, cursor: String? = null): OrganizationInvitePage
    suspend fun inviteDetails(id: OrganizationId, invite: OrganizationId): OrganizationInvite
    suspend fun revokeInvite(id: OrganizationId, invite: OrganizationId, expectedVersion: Int,
        intent: OrganizationId): OrganizationInvite

    suspend fun availability(id: OrganizationId): OrganizationAvailability
    suspend fun shareAvailability(id: OrganizationId, grant: OrganizationGrant, intent: OrganizationId): OrganizationGrant
    suspend fun revokeAvailability(id: OrganizationId, expectedVersion: Int, intent: OrganizationId)

    suspend fun schedules(id: OrganizationId): List<OrganizationSchedule>
    suspend fun schedule(id: OrganizationId, schedule: OrganizationId): OrganizationSchedule
    suspend fun saveSchedule(id: OrganizationId, schedule: OrganizationId?, name: String, slots: List<OrganizationSlot>,
        expectedVersion: Int?, intent: OrganizationId, constraints: OrganizationScheduleLimits? = null): OrganizationSchedule
    suspend fun solve(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, intent: OrganizationId): OrganizationPlan
    suspend fun review(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int,
        assignments: List<OrganizationAssignment>, intent: OrganizationId): OrganizationSchedule
    suspend fun publish(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, intent: OrganizationId): OrganizationSchedule
    suspend fun respond(id: OrganizationId, schedule: OrganizationId, expectedVersion: Int, slot: OrganizationId,
        response: OrganizationResponse, intent: OrganizationId): OrganizationSchedule
}
