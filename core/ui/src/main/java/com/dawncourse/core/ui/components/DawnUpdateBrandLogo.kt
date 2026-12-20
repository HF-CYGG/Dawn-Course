package com.dawncourse.core.ui.components

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.dawncourse.core.ui.R

/** 绘制 Dawn 品牌图案，尺寸与外轮廓由调用方决定。 */
@Composable
fun DawnUpdateBrandLogo(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.dawn_update_brand_logo),
        contentDescription = null,
        modifier = modifier,
    )
}
