package com.dawncourse.feature.update

/** 用户发起的退场意图；回调仅在消费了当次更新对象并将关闭窗口时返回 true。 */
enum class UpdateSheetCloseAction {
    /** 返回、关闭或稍后处理。 */
    Dismiss,
    /** 忽略当前可选发布。 */
    Skip,
    /** 将当前下载或校验留在后台。 */
    Background,
    /** 重新尝试当前诊断对应的操作。 */
    Retry,
}

/** 冻结用户点击时的业务回调，保留旧入口的 Unit 消费约定。 */
internal fun updateSheetCloseCallback(
    action: UpdateSheetCloseAction,
    onCloseAction: ((UpdateSheetCloseAction) -> Boolean)?,
    legacy: () -> Unit,
): () -> Boolean = {
    if (onCloseAction != null) onCloseAction(action)
    else {
        legacy()
        true
    }
}
