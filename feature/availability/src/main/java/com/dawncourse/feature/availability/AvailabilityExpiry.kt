package com.dawncourse.feature.availability

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

internal suspend fun awaitAvailabilityExpiry(
    deadline: Instant,
    now: () -> Instant = Instant::now,
    pause: suspend (Long) -> Unit = { delay(it) },
) {
    while (true) {
        val remaining = Duration.between(now(), deadline)
        if (remaining.isZero || remaining.isNegative) return
        // 毫秒向上取整，唤醒后再读时钟，避免边界前的一次唤醒吞掉到期事件。
        val millis = remaining.toMillis()
        pause(millis + if (remaining.minusMillis(millis).isZero) 0L else 1L)
    }
}
