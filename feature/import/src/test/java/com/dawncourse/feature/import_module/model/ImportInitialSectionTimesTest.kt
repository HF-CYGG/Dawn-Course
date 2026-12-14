package com.dawncourse.feature.import_module.model

import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.SectionTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportInitialSectionTimesTest {
    @Test
    fun rejectsExplicitZeroDurationForNewDestinations() {
        val times = listOf(SectionTime("07:00", "07:45"), SectionTime("8:00", "08:00"))
        val expected = "第 2 节开始和结束时间相同，请重新配置作息"
        assertEquals(expected, initialImportSectionTimeError(ImportDestination.NewSemester(1), times))
        assertEquals(expected, initialImportSectionTimeError(ImportDestination.NewProfile, times))
    }

    @Test
    fun letsUnconfiguredAndMidnightTimesKeepTheirExistingSemantics() {
        val destination = ImportDestination.NewSemester(1)
        assertNull(initialImportSectionTimeError(destination, emptyList()))
        assertNull(initialImportSectionTimeError(destination, listOf(SectionTime("", ""))))
        assertNull(initialImportSectionTimeError(destination, listOf(SectionTime("00:00", "24:00"))))
        assertNull(initialImportSectionTimeError(destination, listOf(SectionTime("23:30", "00:15"))))
    }

    @Test
    fun existingSemesterMergeDoesNotValidateUnwrittenDraftTimes() {
        val draft = listOf(SectionTime("08:00", "08:00"))
        assertNull(initialImportSectionTimeError(ImportDestination.OverwriteSemester(1, 2), draft))
    }
}
