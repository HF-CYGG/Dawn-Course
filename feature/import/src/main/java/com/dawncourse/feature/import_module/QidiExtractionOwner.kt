package com.dawncourse.feature.import_module

/** 一次起迪提取的取消权。页面保留文档身份，解析和写入只接收这个令牌。 */
internal class QidiExtractionOwner {
    @Volatile
    var isActive: Boolean = true
        private set

    fun invalidate() { isActive = false }
}
