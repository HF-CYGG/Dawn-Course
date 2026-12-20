package com.dawncourse.app

import com.dawncourse.core.ui.theme.DawnPageTransitionType

/** 同时接受导航模板与实际路径。共享课表与互传预览只接受已注册的参数形状。 */
internal fun resolvePageTransitionType(route: String?): DawnPageTransitionType {
    val isModal = when (route?.substringBefore('?')) {
        "import", "profile_import", "course_editor" -> true
        else -> route == "shared_timetable/{requestId}" ||
            route?.takeIf { it.startsWith("shared_timetable/") }
                ?.substringAfter('/')?.toLongOrNull()?.let { it > 0 } == true
    }
    return if (isModal) DawnPageTransitionType.MODAL_RISE else DawnPageTransitionType.SPATIAL_PUSH
}
