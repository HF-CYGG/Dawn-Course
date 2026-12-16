package com.dawncourse.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnDialogAction
import com.dawncourse.core.ui.components.DawnDialogActionKind
import com.dawncourse.core.ui.components.DawnDialogActions
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 日历只接受可视年份内的初值，允许旧手输值继续留在上一级表单。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberScheduleDatePickerState(date: LocalDate?): DatePickerState {
    val selectableDate = date?.takeIf { it.year in DatePickerDefaults.YearRange }
    return rememberDatePickerState(
        initialSelectedDateMillis = selectableDate?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
    )
}

/** Material 3 用 UTC 毫秒表示日历日，学期表单自行转换为本地起始时间戳。 */
internal fun Long.toScheduleDate(): LocalDate = Instant.ofEpochMilli(this).atOffset(ZoneOffset.UTC).toLocalDate()
