package com.dawncourse.feature.timetable.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 构建身份、独立的授权位与运行时条件都是厂商模板的必要条件。 */
class FollowedNotificationRouteTest {
    private val os2 = XiaomiFocusApproval(true, "scenario_os2_fixture")
    private val os3 = XiaomiFocusApproval(true, "scenario_os3_fixture")
    private val compatible = FollowedNotificationCapabilities(
        xiaomiDevice = true, protocol = 3, islandSupported = true, focusAllowed = true,
        xiaomiIdentityMatches = true, os2 = os2, os3 = os3, canPostPromoted = true,
    )

    @Test
    fun `无 AppID 缺签名或构建类型不匹配无法绑定小米身份`() {
        val fingerprint = "7a".repeat(32)
        val identity = XiaomiFocusIdentity("com.dawncourse.app", "123456789123", false, false, fingerprint)
        assertTrue(identity.matches { fingerprint.uppercase() })
        assertFalse(identity.matches { "9a".repeat(32) })
        assertFalse(identity.matches { null })
        assertFalse(identity.copy(packageName = "com.example.other").matches { fingerprint })
        assertFalse(identity.copy(appId = "").matches { fingerprint })
        assertFalse(identity.copy(configuredDebug = null).matches { fingerprint })
        assertFalse(identity.copy(actualDebug = true).matches { fingerprint })
        assertFalse(identity.copy(expectedSignature = "").matches { fingerprint })
    }

    @Test
    fun `各路线需要对应协议授权与设备能力`() {
        assertEquals(FollowedNotificationRoute.HYPER_OS_3, compatible.select())
        assertEquals(FollowedNotificationRoute.HYPER_OS_2, compatible.copy(protocol = 2, islandSupported = false).select())

        val blocks = listOf(
            compatible.copy(os3 = os3.copy(enabled = false)),
            compatible.copy(os3 = os3.copy(business = "")),
            compatible.copy(os3 = os3.copy(business = "taxi")),
            compatible.copy(protocol = 2, os2 = XiaomiFocusApproval()),
            compatible.copy(protocol = 1),
            compatible.copy(protocol = 4),
            compatible.copy(xiaomiIdentityMatches = false),
            compatible.copy(focusAllowed = false),
            compatible.copy(islandSupported = false),
            compatible.copy(xiaomiDevice = false),
        )
        blocks.forEach { caps ->
            assertEquals(FollowedNotificationRoute.ANDROID_LIVE_UPDATE, caps.select())
            assertNull(XiaomiFocusTemplate.build(caps, "课程", "上课中", "10:00", "取消关注", 61, true))
        }
        assertEquals(FollowedNotificationRoute.STANDARD, FollowedNotificationCapabilities().select())
        assertEquals(
            FollowedNotificationRoute.STANDARD,
            FollowedNotificationCapabilities(canPostPromoted = true, channelPromotable = false).select(),
        )
    }

    @Test
    fun `OS2 模板只有焦点通知内容且向上取整分钟超时`() {
        val params = parameters(compatible.copy(protocol = 2, islandSupported = false), 61, newSession = true)
        assertEquals(os2.business, params["business"])
        assertEquals(1, params["protocol"])
        assertEquals("上课中", params["ticker"])
        assertEquals(mapOf("type" to 2, "title" to "测试课程", "content" to "上课中 · 10:00 下课"), params["baseInfo"])
        assertEquals(2, params["timeout"])
        assertEquals(false, params["filterWhenNoPermission"])
        assertEquals("reopen", params["reopen"])
        assertNull(params["param_island"])
    }

    @Test
    fun `OS3 模板提供大小岛与本地撤销动作且岛超时单位为秒`() {
        val params = parameters(compatible, 61, newSession = false)
        assertEquals(os3.business, params["business"])
        assertEquals("close", params["reopen"])
        assertEquals(false, params["islandFirstFloat"])
        assertEquals(false, params["enableFloat"])
        val island = params["param_island"] as Map<*, *>
        assertEquals(61, island["islandTimeout"])
        assertEquals(false, island["islandOrder"])
        val big = island["bigIslandArea"] as Map<*, *>
        val small = island["smallIslandArea"] as Map<*, *>
        assertNotNull(big["imageTextInfoLeft"])
        assertEquals(mapOf("type" to 1, "pic" to XiaomiFocusTemplate.ICON), small["picInfo"])
        val hint = params["hintInfo"] as Map<*, *>
        assertEquals(mapOf("action" to XiaomiFocusTemplate.STOP), hint["actionInfo"])
        assertNull(XiaomiFocusTemplate.build(compatible, "课程", "上课中", "10:00", "取消关注", 0, false))
    }

    private fun parameters(caps: FollowedNotificationCapabilities, seconds: Int, newSession: Boolean): Map<*, *> =
        XiaomiFocusTemplate.build(caps, "测试课程", "上课中", "10:00", "取消关注", seconds, newSession)
            ?.get("param_v2") as Map<*, *>
}
