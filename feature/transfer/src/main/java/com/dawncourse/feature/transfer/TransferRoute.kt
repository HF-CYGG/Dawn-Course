package com.dawncourse.feature.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.dawncourse.core.ui.components.DawnEasedBottomBar
import com.dawncourse.core.ui.theme.rememberListInsets

@Composable
internal fun TransferPageWithActions(
    modifier: Modifier,
    active: Boolean,
    showActions: Boolean = true,
    bottomSpacing: Dp = 16.dp,
    content: LazyListScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    val listInset = rememberListInsets()
    // 与 DawnEasedBottomBar 的装饰层等高，末项可滚到羽化上方。
    val fadeHeight = 24.dp
    val bottomPadding = bottomSpacing + if (showActions) fadeHeight else 0.dp
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 632.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = listInset, end = listInset, top = 8.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = active,
            content = content,
        )
        if (showActions) {
            DawnEasedBottomBar(
                modifier = Modifier.layout { measurable, constraints ->
                    val overlap = fadeHeight.roundToPx()
                    val bar = measurable.measure(constraints.offset(vertical = overlap))
                    // 父布局只为实色按钮区及剩余系统安全区预留空间。
                    layout(bar.width, bar.height - overlap) { bar.placeRelative(0, -overlap) }
                },
                content = actions,
            )
        }
    }
}
