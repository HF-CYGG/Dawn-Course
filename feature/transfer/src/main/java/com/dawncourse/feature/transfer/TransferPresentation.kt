package com.dawncourse.feature.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.codec.DawnShareProtection
import java.time.DayOfWeek
import java.time.format.TextStyle

/** 获准发送后生成的同一份 .dawnshare 字节，可独立交给不同通道。 */
@Immutable
class TransferPayload internal constructor(bytes: ByteArray) {
    private val data = bytes.copyOf()
    val size: Int get() = data.size

    /** 调用方拥有此副本，可在通道关闭时擦除。 */
    fun copyBytes(): ByteArray = data.copyOf()

    companion object {
        /** 包括密码信封开销的收件上限，通道应在接收或分配前检查。 */
        const val MAX_BYTES: Int = DawnShareProtection.MAX_ENVELOPE_BYTES
    }
}

/** 互传的旧入口、课表发送入口和课表接收入口共用同一预览。 */
enum class TransferEntryPoint {
    /** 同时提供发送与接收。 */
    HUB,
    /** 显示发送配置及隐私选项。 */
    SEND,
    /** 显示接收方式及收件结果。 */
    RECEIVE,
}

/** 通道仅在用户选定后挂载，退出组合时应关闭占用的资源和许可请求。 */
class TransferTransportHosts(
    val lan: (@Composable (TransferTransportSession) -> Unit)? = null,
    val bluetooth: (@Composable (TransferTransportSession) -> Unit)? = null,
    val qr: (@Composable (TransferTransportSession) -> Unit)? = null,
    val nfc: (@Composable (TransferTransportSession) -> Unit)? = null,
)

/** 空发送载荷表示收件。主线程回调在离开此会话后失效。 */
class TransferTransportSession internal constructor(
    val outgoing: TransferPayload?,
    private val submit: (ByteArray, TransferReceiptSink?) -> Boolean,
    val close: () -> Unit,
    startReceiving: Boolean = false,
    private val isCurrent: () -> Boolean = { true },
) {
    private var receiveStartRequested = outgoing == null && startReceiving

    /** 课表入口选中通道已表达接收意图，当前会话在前台最多消费一次。 */
    @MainThread
    fun takeReceiveStartRequest(): Boolean {
        if (!receiveStartRequested || !isCurrent()) return false
        receiveStartRequested = false
        return true
    }

    /** 返回 true 后由路由接管回执句柄。返回 false 时仍由调用方关闭句柄。 */
    @MainThread
    fun submitReceivedPackage(bytes: ByteArray, receipt: TransferReceiptSink? = null): Boolean = submit(bytes, receipt)

    companion object {
        /** 从接管收件字节开始计时，预览期间沿用同一个截止时间。 */
        const val RECEIPT_TIMEOUT_MILLIS = 120_000L
    }
}

/** 接收端只报告实际达到的阶段，导入中断后最后收到的事件仍然有效。 */
enum class TransferReceiptStage {
    /** 已收齐字节并接管校验。 */
    RECEIVED,
    /** 包已识别为密码信封，仍需解锁。 */
    LOCKED,
    /** 已验证完整性，可进入预览。 */
    VERIFIED,
    /** 仓库确认已导入或命中有效的原导入回执。 */
    IMPORTED,
    /** 收齐后未通过包结构、限额或完整性校验。 */
    REJECTED,
}

/** 在线通道可移交独立发送句柄。主线程事件仅排队，实际网络写入由通道负责。 */
interface TransferReceiptSink {
    /** 通道发送 IMPORTED 或 REJECTED 后关闭连接，发送受通道截止时间约束。 */
    @MainThread
    fun onStage(stage: TransferReceiptStage)

    /** 用户取消、路由退出、接管新包或超时时，关闭当前回执。 */
    @MainThread
    fun close()
}

/** 用应用语言显示课表中的星期与节次，教师和地点为空时省略。 */
@Composable
internal fun transferCourseSubtitle(
    dayOfWeek: Int,
    startSection: Int,
    duration: Int,
    teacher: String,
    location: String,
): String {
    val locale = LocalConfiguration.current.locales[0]
    val day = dayOfWeek.takeIf { it in 1..7 }?.let(DayOfWeek::of)?.getDisplayName(TextStyle.FULL, locale)
    val period = if (duration == 1) {
        stringResource(R.string.transfer_single_period, startSection)
    } else {
        stringResource(R.string.transfer_period_range, startSection, startSection + duration - 1)
    }
    return listOfNotNull(day, period, teacher.takeIf(String::isNotBlank), location.takeIf(String::isNotBlank))
        .joinToString(stringResource(R.string.transfer_details_separator))
}

/** 发送与接收的选课项共用整行勾选语义。 */
@Composable
internal fun TransferCourseCheckbox(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = surfaces.onSurface)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 窄窗口及大字模式将互传底部双操作纵排，保证按钮文案和触控面积。 */
@Composable
internal fun TransferActionPair(
    leadingWeight: Float = 1f,
    leading: @Composable (Modifier) -> Unit,
    trailing: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val buttonSize = Modifier.heightIn(min = 48.dp)
        if (maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                leading(buttonSize.fillMaxWidth())
                trailing(buttonSize.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading(buttonSize.weight(leadingWeight))
                trailing(buttonSize.weight(1f))
            }
        }
    }
}
