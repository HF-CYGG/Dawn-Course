package com.dawncourse.core.data.local.entity

import androidx.room.Entity

/** 保留作用域的当前修订和删除记录。恢复与级联删除不得删除事件。 */
@Entity(tableName = "schedule_changes", primaryKeys = ["profileUuid", "semesterId"])
data class ScheduleChangeEntity(
    val profileUuid: String,
    val semesterId: Long,
    val generation: String,
    val revision: Long,
    val deleted: Boolean,
    val pending: Boolean,
)

/** 每个命名消费者在一个作用域内只保留最近确认的版本。 */
@Entity(tableName = "schedule_change_receipts", primaryKeys = ["consumer", "profileUuid", "semesterId"])
data class ScheduleChangeReceiptEntity(
    val consumer: String,
    val profileUuid: String,
    val semesterId: Long,
    val generation: String,
    val revision: Long,
)
