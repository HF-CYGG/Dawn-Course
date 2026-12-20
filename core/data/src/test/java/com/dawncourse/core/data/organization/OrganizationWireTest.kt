package com.dawncourse.core.data.organization

import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationRole
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OrganizationWireTest {
    @Test fun memberAndSlotAcceptTheirDifferentContractLimits() {
        val roster = JsonObject().apply {
            add("departments", JsonArray())
            add("tags", JsonArray())
            add("members", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("id", OrganizationId.create().value)
                    addProperty("displayName", "测试成员")
                    addProperty("role", "MEMBER")
                    add("tagIds", ids(32))
                })
            })
        }
        assertEquals(32, OrganizationWire.roster(roster).members.single().tagIds.size)
        roster.getAsJsonArray("members")[0].asJsonObject.add("tagIds", ids(33))
        assertThrows(IllegalStateException::class.java) { OrganizationWire.roster(roster) }

        val slot = JsonObject().apply {
            addProperty("id", OrganizationId.create().value)
            addProperty("startAt", "2026-12-17T00:00:00Z")
            addProperty("endAt", "2026-12-17T01:00:00Z")
            addProperty("requiredCount", 1)
            add("requiredTagIds", ids(16))
        }
        val schedule = JsonObject().apply {
            addProperty("id", OrganizationId.create().value)
            addProperty("name", "测试草稿")
            addProperty("version", 1)
            addProperty("state", "DRAFT")
            add("slots", JsonArray().apply { add(slot) })
        }
        assertEquals(16, OrganizationWire.schedule(schedule).slots.single().requiredTagIds.size)
        slot.add("requiredTagIds", ids(17))
        assertThrows(IllegalStateException::class.java) { OrganizationWire.schedule(schedule) }
    }

    @Test fun inviteVersionAndRemainingUsesAreReadWithoutSecretFields() {
        val invite = JsonObject().apply {
            addProperty("id", OrganizationId.create().value)
            addProperty("role", "MEMBER")
            addProperty("expiresAt", "2026-12-17T00:00:00Z")
            addProperty("maxUses", 5)
            addProperty("remainingUses", 0)
            addProperty("revoked", false)
            addProperty("version", 6)
        }
        val reread = OrganizationWire.invite(invite)
        assertEquals(OrganizationRole.MEMBER, reread.role)
        assertEquals(6, reread.version)
        assertFalse(reread.canRevoke(reread.expiresAt.minusSeconds(1)))
        invite.addProperty("remainingUses", 6)
        assertThrows(IllegalStateException::class.java) { OrganizationWire.invite(invite) }
    }

    @Test fun elevenInvitePagesCarryMoreThanTheFormerLocalLimit() {
        val firstTen = (1..10).map { page -> invitePage(100, "page_$page") }
        val last = invitePage(1, null)
        assertEquals(1001, (firstTen + last).flatMap { it.invites }.map { it.id }.distinct().size)
        assertEquals("page_10", firstTen.last().nextCursor)
        assertNull(last.nextCursor)
        assertThrows(IllegalStateException::class.java) { invitePage(101, "invalid_page") }
    }

    private fun invitePage(size: Int, cursor: String?) = OrganizationWire.invites(JsonObject().apply {
        add("invites", JsonArray().apply {
            repeat(size) {
                add(JsonObject().apply {
                    addProperty("id", OrganizationId.create().value)
                    addProperty("role", "MEMBER")
                    addProperty("expiresAt", "2026-12-17T00:00:00Z")
                    addProperty("maxUses", 1)
                    addProperty("remainingUses", 1)
                    addProperty("revoked", false)
                    addProperty("version", 1)
                })
            }
        })
        if (cursor == null) add("nextCursor", JsonNull.INSTANCE) else addProperty("nextCursor", cursor)
    })

    private fun ids(count: Int): JsonArray = JsonArray().apply {
        repeat(count) { add(OrganizationId.create().value) }
    }
}
