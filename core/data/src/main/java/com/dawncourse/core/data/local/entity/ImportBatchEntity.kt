package com.dawncourse.core.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 与课程变更一并提交的撤销记录。 */
@Entity(
    tableName = "import_batches",
    foreignKeys = [ForeignKey(
        entity = SemesterEntity::class,
        parentColumns = ["id"],
        childColumns = ["semesterId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("semesterId")],
)
data class ImportBatchEntity(@PrimaryKey val id: String, val semesterId: Long, val payload: String)
