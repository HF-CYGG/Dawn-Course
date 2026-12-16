package com.dawncourse.feature.widget.startup

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Widget 启动初始化器依赖测试。
 */
class WidgetSyncInitializerTest {

    @Test
    fun `保留的旧初始化标识没有自动启动依赖`() {
        val dependencies = WidgetSyncInitializer().dependencies()

        assertTrue(dependencies.isEmpty())
    }
}
