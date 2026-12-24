package com.dawncourse.feature.transfer.transport.nfc

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.NfcManager
import android.nfc.cardemulation.CardEmulation
import android.util.Log
import androidx.annotation.MainThread

/** 回收系统持久化的调试候选 AID。须在主线程调用，活跃传输占用期间会跳过。 */
@MainThread
fun recoverDawnNfcCandidateAids(context: Context) {
    if (DawnNfcRoute.occupied ||
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)
    ) return
    val emulation = runCatching {
        context.getSystemService(NfcManager::class.java)?.defaultAdapter?.let { CardEmulation.getInstance(it) }
    }.getOrNull() ?: return
    emulation.dawnCandidateAids(context).reclaim()
}

@MainThread
internal fun CardEmulation.dawnCandidateAids(context: Context): NfcCandidateAidRegistration {
    val service = ComponentName(context, DawnNfcService::class.java)
    val category = CardEmulation.CATEGORY_OTHER
    return NfcCandidateAidRegistration(
        getAids = { getAidsForService(service, category) },
        registerAids = { registerAidsForService(service, category, it) },
        removeAids = { removeAidsForService(service, category) },
        onUnconfirmedReclaim = {
            Log.w("DawnNfcCandidate", "无法确认调试 NFC 动态 AID 已撤销，后续启动或启用发送时将重新检查。")
        },
    )
}

/** 只操作本应用 HCE 服务的 other 动态组。清理和安装都由同一进程主线程串行执行。 */
@MainThread
internal class NfcCandidateAidRegistration(
    private val getAids: () -> List<String>?,
    private val registerAids: (List<String>) -> Boolean,
    private val removeAids: () -> Boolean,
    private val onUnconfirmedReclaim: () -> Unit = {},
) {
    /** 系统动态组的撤销结果。 */
    enum class Reclaim {
        /** 动态组为空，可使用原静态私有 AID。 */
        CLEAR,

        /** 返回了其他完整列表，保留原有注册。 */
        PRESERVED,

        /** 查询失败、撤销失败或回读不符，候选保持停用并等待下一次恢复。 */
        UNCONFIRMED,
    }

    private enum class Group { ABSENT, OWNED, OTHER }

    // getAidsForService 在服务异常时也可能返回 null，已尝试写入后不能只凭空回读确认撤销。
    private var awaitingRemoval = false

    fun tryRegister(): Boolean {
        if (reclaim() != Reclaim.CLEAR) return false
        // 动态组覆盖静态组，因此必须同时注册私有 AID。
        awaitingRemoval = true
        val registered = runCatching { registerAids(candidateAids) }.getOrDefault(false)
        if (registered && readGroup() == Group.OWNED) return true
        // 系统调用未确认也可能已留下注册，按完整列表识别并回收。
        reclaim()
        return false
    }

    fun reclaim(): Reclaim {
        val result = when (readGroup()) {
            Group.ABSENT -> if (awaitingRemoval) Reclaim.UNCONFIRMED else Reclaim.CLEAR
            Group.OTHER -> Reclaim.PRESERVED
            Group.OWNED -> {
                // 撤销按整个类别执行，返回成功且回读无动态组才算确认。
                val removed = runCatching(removeAids).getOrDefault(false)
                awaitingRemoval = !removed
                if (removed && readGroup() == Group.ABSENT) Reclaim.CLEAR else Reclaim.UNCONFIRMED
            }
            null -> Reclaim.UNCONFIRMED
        }
        if (result == Reclaim.UNCONFIRMED) onUnconfirmedReclaim()
        return result
    }

    private fun readGroup(): Group? = runCatching {
        val aids = getAids() ?: return@runCatching Group.ABSENT
        val exact = aids.size == candidateAids.size && candidateAids.all { expected ->
            aids.any { it.equals(expected, ignoreCase = true) }
        }
        if (exact) Group.OWNED else Group.OTHER
    }.getOrNull()

    private companion object {
        val candidateAids = listOf(NfcApdu.AID, NfcType4.AID)
    }
}
