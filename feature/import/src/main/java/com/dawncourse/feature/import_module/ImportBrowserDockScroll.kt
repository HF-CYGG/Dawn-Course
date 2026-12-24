package com.dawncourse.feature.import_module

/** 累计同向滚动，方向折返后重算，避免网页的小幅抖动反复触发收放。 */
internal class ImportBrowserDockScroll {
    private var distancePx = 0f

    /**
     * 返回当前收起状态。距离和本次增量均以像素传入，由当前浏览器在主线程调用。
     */
    fun update(deltaPx: Int, compact: Boolean, collapsePx: Float, expandPx: Float): Boolean {
        if (deltaPx == 0) return compact
        val movingTowardOtherState = if (compact) deltaPx < 0 else deltaPx > 0
        if (!movingTowardOtherState) {
            reset()
            return compact
        }
        distancePx += deltaPx
        val reachedThreshold = if (compact) distancePx <= -expandPx else distancePx >= collapsePx
        if (!reachedThreshold) return compact
        reset()
        return !compact
    }

    fun reset() {
        distancePx = 0f
    }
}
