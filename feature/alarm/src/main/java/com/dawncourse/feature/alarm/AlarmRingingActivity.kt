package com.dawncourse.feature.alarm

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AlarmOff
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.dawncourse.core.ui.components.DawnGlyphPlate
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnTheme
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RingingPageColor = Color(0xFF0D0F13)

/** 允许在设备已首次解锁后的锁屏上控制闹钟，锁屏时隐藏课程名。 */
class AlarmRingingActivity : ComponentActivity() {
    private var alarm by mutableStateOf<AlarmRef?>(null)
    private var runtime by mutableStateOf<AlarmRuntime?>(null)

    // 保存生命周期和焦点事实，课程展示时再查询真实锁屏状态。
    private var resumed by mutableStateOf(false)
    private var windowFocused by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ref = intent.alarmRef()
        if (ref == null || !readAlarmPermissions(this).unlocked) {
            finish()
            return
        }
        window.setBackgroundDrawable(ColorDrawable(RingingPageColor.toArgb()))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        alarm = ref
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        lifecycleScope.launch {
            runtime = withContext(Dispatchers.IO) {
                try {
                    AlarmRuntime.get(applicationContext)
                } catch (failure: Exception) {
                    AlarmRuntime.logFailure("ringing UI", failure)
                    null
                }
            }
            if (runtime == null) finish()
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        setContent {
            val ledger = runtime?.state?.collectAsState()?.value
            val claimed = alarm
            val day = claimed?.let { ledger?.profiles?.get(it.profileUuid)?.matching(it) }
            val ringing = day?.phase == AlarmPhase.RINGING
            var wasRinging by remember(claimed) { mutableStateOf(false) }
            LaunchedEffect(ringing, ledger != null, day != null) {
                if (ringing) wasRinging = true
                else if (wasRinging || (ledger != null && day == null)) finish()
            }
            val foreground = resumed && windowFocused && hasWindowFocus()
            val now by produceState(ZonedDateTime.now(), resumed) {
                while (resumed) {
                    val current = ZonedDateTime.now()
                    value = current
                    delay(1_000L - current.nano / 1_000_000L)
                }
            }
            // 同一次重组读取时钟和 Keyguard，解锁结果不会跨帧存入状态。
            val currentTime = now
            val courseTitle = if (foreground && keyguard?.isKeyguardLocked == false) {
                day?.target?.title?.takeIf(String::isNotBlank)
            } else null
            val dismiss: (() -> Unit)?
            val snooze: (() -> Unit)?
            if (ringing && claimed != null) {
                dismiss = { sendBroadcast(alarmActionIntent(this@AlarmRingingActivity, claimed, ALARM_DISMISS)) }
                snooze = { sendBroadcast(alarmActionIntent(this@AlarmRingingActivity, claimed, ALARM_SNOOZE)) }
            } else {
                dismiss = null
                snooze = null
            }
            DawnTheme(darkTheme = true) {
                RingingAlarmScreen(currentTime, day?.phase, courseTitle, ringing && foreground, dismiss, snooze, ::finish)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        windowFocused = hasWindowFocus()
        resumed = true
    }

    override fun onPause() {
        resumed = false
        windowFocused = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        windowFocused = hasFocus
        super.onWindowFocusChanged(hasFocus)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        alarm = intent.alarmRef()
        if (alarm == null) finish()
    }
}

/** 夜间响铃始终使用独立深色画布，只有真实响铃才展示关闭与贪睡。 */
@Composable
private fun RingingAlarmScreen(
    currentTime: ZonedDateTime,
    phase: AlarmPhase?,
    courseTitle: String?,
    animate: Boolean,
    onDismissAlarm: (() -> Unit)?,
    onSnoozeAlarm: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val clock = DateTimeFormatter.ofPattern("HH:mm", locale).format(currentTime)
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(currentTime)
    val label = when {
        phase == null -> R.string.smart_alarm_status_waiting
        phase.isScheduled -> R.string.smart_alarm_upcoming
        else -> phaseLabel(phase)
    }
    Surface(modifier = Modifier.fillMaxSize(), color = RingingPageColor, contentColor = surfaces.onSurface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    RingingGlyph(animate)
                    AlarmStatusPill(stringResource(label), phase?.let(::phaseTone) ?: DawnGlyphTone.Neutral)
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val fontSize = (maxWidth.value / (3.4f * LocalDensity.current.fontScale)).coerceAtMost(64f)
                        Text(
                            clock,
                            style = MaterialTheme.typography.displayLarge.tabularNumbers().copy(
                                fontWeight = FontWeight.Light,
                                fontSize = fontSize.sp,
                                lineHeight = (fontSize * 1.15f).sp,
                            ),
                            color = surfaces.onSurface,
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                    Text(
                        date,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    )
                    if (courseTitle != null) {
                        Surface(
                            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                            color = surfaces.card,
                            contentColor = surfaces.onSurface,
                        ) {
                            Text(
                                courseTitle,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (phase == AlarmPhase.DELIVERY_FAILED || phase == AlarmPhase.UNVERIFIED) {
                        Text(
                            stringResource(if (phase == AlarmPhase.DELIVERY_FAILED)
                                R.string.smart_alarm_delivery_failed else R.string.smart_alarm_unverified),
                            textAlign = TextAlign.Center,
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (onDismissAlarm != null && onSnoozeAlarm != null) {
                    Button(
                        onClick = onDismissAlarm,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        RingingActionLabel(Icons.Rounded.AlarmOff, stringResource(R.string.smart_alarm_dismiss))
                    }
                    FilledTonalButton(
                        onClick = onSnoozeAlarm,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        RingingActionLabel(Icons.Rounded.Snooze, stringResource(R.string.smart_alarm_snooze))
                    }
                } else {
                    TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.smart_alarm_back))
                    }
                }
            }
        }
    }
}

/** 只在前台响铃且允许动效时做柔和脉冲，图标始终留在同一触控布局内。 */
@Composable
private fun RingingGlyph(animate: Boolean) {
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (animate && !LocalReducedMotion.current) {
            val pulse = rememberInfiniteTransition(label = "alarmPulse")
            val scale by pulse.animateFloat(
                initialValue = 1f,
                targetValue = 1.10f,
                animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
                label = "alarmBadgeScale",
            )
            DawnGlyphPlate(Icons.Rounded.Alarm, DawnGlyphTone.Primary, size = 56.dp,
                modifier = Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            )
        } else {
            DawnGlyphPlate(Icons.Rounded.Alarm, DawnGlyphTone.Primary, size = 56.dp)
        }
    }
}

@Composable
private fun RingingActionLabel(icon: ImageVector, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(label, textAlign = TextAlign.Center)
    }
}
