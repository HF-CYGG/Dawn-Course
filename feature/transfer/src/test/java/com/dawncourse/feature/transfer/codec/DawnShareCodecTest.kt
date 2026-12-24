package com.dawncourse.feature.transfer.codec

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.feature.transfer.TransferPayload
import com.google.gson.JsonArray
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DawnShareCodecTest {
    private val day = LocalDate.of(2026, 12, 14)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = day.atStartOfDay(zone).toInstant()
    private val end = start.plusSeconds(3600)
    private val active = ScheduleScope("private-profile", 23L)

    @Test fun versionTwoSelectedCoursesOmitSchoolTimesAndRulesWhileLegacyPackagesKeepThem() {
        val snapshot = fixture()
        val ids = setOf(923456L)
        val legacy = read(DawnShareType.SELECTED_COURSES, snapshot, ids)
        val v2 = DawnSharePayloads.coursesOnly(snapshot, ids)
        val gzip = DawnShareCodec.encode(DawnShareType.SELECTED_COURSES, v2, start,
            schemaVersion = DawnShareCodec.COURSES_ONLY_VERSION)
        val raw = GZIPInputStream(gzip.inputStream()).use { it.readBytes() }
        assertEquals(1, legacy.schemaVersion)
        assertTrue(legacy.payload().has("sectionTimes"))
        assertEquals(1, legacy.payload().getAsJsonArray("occurrenceOverrides").size())
        listOf(gzip, raw).forEach { bytes ->
            val verified = DawnShareCodec.decode(bytes.inputStream())
            assertTrue(verified.coursesOnly)
            assertEquals(setOf("semester", "courses"), verified.payload().keySet())
            val merge = SharedImportDestination.ExistingSemester(active, SharedSemesterStrategy.MERGE_SELECTED_COURSES)
            val fresh = SharedImportDestination.NewSemester(48, active.profileUuid)
            listOf(merge, fresh, SharedImportDestination.NewProfile("New")).forEach { destination ->
                val content = verified.importRequest(destination, setOf("c1")).payload as SharedImportPayload.CoursesOnly
                assertEquals("English", content.courses.single().course.name)
                assertEquals(day, content.startDate)
            }
            listOf(SharedSemesterStrategy.OVERWRITE_SEMESTER, SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE).forEach { strategy ->
                assertThrows(IllegalArgumentException::class.java) {
                    verified.importRequest(SharedImportDestination.ExistingSemester(active, strategy), setOf("c1"))
                }
            }
        }
        val invalid = v2.deepCopy().apply { add("occurrenceOverrides", JsonArray()) }
        assertEquals(DawnShareError.INVALID, assertThrows(DawnShareException::class.java) {
            DawnShareCodec.encode(DawnShareType.SELECTED_COURSES, invalid, start, schemaVersion = 2)
        }.reason)
    }

    @Test fun exportPrivacyRemovesBothDefaultAndRescheduledLocationsAndFiltersForeignCourses() {
        val base = fixture()
        val row = base.courses.last().copy(teacher = "Teacher fixture", location = "Room fixture")
        val snapshot = base.copy(
            courses = listOf(row, row.copy(id = 313L, semesterId = 991L, name = "Foreign fixture")),
            policy = base.policy.copy(occurrenceOverrides = base.policy.occurrenceOverrides.map {
                it.copy(location = "Rescheduled room")
            }),
        )
        val redacted = DawnSharePayloads.timetable(DawnShareType.TIMETABLE, snapshot, "", hideTeacher = true, hideLocation = true)
        val course = redacted.getAsJsonArray("courses").single().asJsonObject
        assertEquals("", course.get("teacher").asString)
        assertEquals("", course.get("location").asString)
        assertFalse(redacted.getAsJsonArray("occurrenceOverrides").single().asJsonObject.has("location"))
        assertEquals("", redacted.getAsJsonObject("school").get("name").asString)
        val exposed = DawnSharePayloads.timetable(DawnShareType.TIMETABLE, snapshot, "School fixture")
        assertEquals("Rescheduled room", exposed.getAsJsonArray("occurrenceOverrides").single().asJsonObject.get("location").asString)
        assertEquals("School fixture", exposed.getAsJsonObject("school").get("name").asString)
        assertThrows(DawnShareException::class.java) { DawnSharePayloads.coursesOnly(snapshot, setOf(313L)) }
    }

    @Test fun transportBytesAreCapturedAndOnlyBecomeVerifiedOrLockedAtTheReceiveBoundary() {
        val source = plainFixture()
        val payload = TransferPayload(source)
        val expected = source.copyOf()
        source.fill(0)
        val copy = payload.copyBytes()
        val received = ReceivedDawnShare(copy)
        copy.fill(0)
        assertTrue(payload.copyBytes().contentEquals(expected))
        val ready = received.read() as DawnShareRead.Ready
        assertEquals(DawnShareType.TIMETABLE, ready.verified.type)
        received.release()

        val password = "synthetic transport password".toCharArray()
        val lockedBytes = DawnShareProtection.protect(expected, password)
        val locked = ReceivedDawnShare(lockedBytes).let {
            try { it.read() as DawnShareRead.Locked } finally { it.release() }
        }
        assertEquals(ready.verified.digest, DawnShareProtection.unlock(locked, password).digest)
        assertEquals(DawnShareError.TOO_LARGE, assertThrows(DawnShareException::class.java) {
            ReceivedDawnShare(ByteArray(TransferPayload.MAX_BYTES + 1))
        }.reason)
    }

    @Test fun fourTypesRoundTripAndCarryOnlySelectedPortableFields() {
        val snapshot = fixture()
        val complete = read(DawnShareType.TIMETABLE, snapshot)
        val partial = read(DawnShareType.SELECTED_COURSES, snapshot, setOf(923456L))
        val school = read(DawnShareType.SCHOOL_CONFIG, snapshot)
        assertEquals(2, complete.payload().getAsJsonArray("courses").size())
        assertEquals(1, partial.payload().getAsJsonArray("courses").size())
        assertEquals("c1", partial.payload().getAsJsonArray("occurrenceOverrides")[0].asJsonObject.get("courseKey").asString)
        val text = partial.payload().toString()
        listOf("personal-note", "private-profile", "923456", "private-adjustment").forEach { assertFalse(text.contains(it)) }
        assertFalse(school.payload().has("courses"))
        assertEquals("Asia/Shanghai", school.payload().getAsJsonObject("school").get("timezone").asString)

        val busy = AvailabilityProfile(AvailabilityInterval(start, end), emptyList(), emptyList(), end,
            listOf(AvailabilityInterval(start, start.plusSeconds(1800))))
        val availability = DawnShareCodec.decode(DawnShareCodec.encode(DawnShareType.AVAILABILITY,
            DawnSharePayloads.availability(busy), start).inputStream())
        assertEquals(setOf("startAt", "endAt", "expiresAt", "busy", "unknown"), availability.payload().keySet())
        assertEquals(listOf(AvailabilityInterval(start, start.plusSeconds(1800))), DawnSharePayloads.readAvailability(availability).busy)
    }

    @Test fun digestDepthAndDecompressedSizeAreEnforced() {
        val bytes = DawnShareCodec.encode(DawnShareType.TIMETABLE,
            DawnSharePayloads.timetable(DawnShareType.TIMETABLE, fixture(), "School"), start)
        val raw = GZIPInputStream(bytes.inputStream()).reader(Charsets.UTF_8).use { it.readText() }
        assertError(DawnShareError.INTEGRITY, raw.replace("School", "Different").byteInputStream())
        assertError(DawnShareError.INVALID, raw.replaceFirst("{", "{\"protocol\":\"dawn.exchange\",").byteInputStream())
        assertError(DawnShareError.UNSUPPORTED_VERSION, raw.replace("\"schemaVersion\":1", "\"schemaVersion\":2").byteInputStream())
        val nested = "[".repeat(35) + "0" + "]".repeat(35)
        assertThrows(DawnShareException::class.java) { DawnShareCodec.decode(nested.byteInputStream()) }
        val overLimit = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(ByteArray(4 * 1024 * 1024 + 1)) }
        }.toByteArray()
        assertError(DawnShareError.TOO_LARGE, overLimit.inputStream())
        assertError(DawnShareError.TOO_LARGE, ByteArray(1024 * 1024 + 1).inputStream())
    }

    @Test fun typeAndForeignRuleValidationRejectsFieldsBeforeExport() {
        val data = DawnSharePayloads.timetable(DawnShareType.TIMETABLE, fixture(), "School")
        data.getAsJsonObject("school").addProperty("credential", "fixture-only")
        assertThrows(DawnShareException::class.java) { DawnShareCodec.encode(DawnShareType.TIMETABLE, data) }
        data.getAsJsonObject("school").remove("credential")
        data.getAsJsonObject("school").addProperty("timezone", "unrecognized/zone")
        assertThrows(DawnShareException::class.java) { DawnShareCodec.encode(DawnShareType.TIMETABLE, data) }
        data.getAsJsonObject("school").addProperty("timezone", "Asia/Shanghai")
        data.getAsJsonArray("occurrenceOverrides")[0].asJsonObject.addProperty("courseKey", "c999")
        assertThrows(DawnShareException::class.java) { DawnShareCodec.encode(DawnShareType.TIMETABLE, data) }
    }

    @Test fun fiveStrategiesMapWithoutLeakingLocalIdsOrAllowingEmptyOverwrite() {
        val verified = read(DawnShareType.TIMETABLE, fixture())
        val selectedKeys = setOf("c2")
        val targets = listOf(SharedImportDestination.NewProfile("New"), SharedImportDestination.NewSemester(47, active.profileUuid),
            SharedImportDestination.ExistingSemester(active, SharedSemesterStrategy.MERGE_SELECTED_COURSES),
            SharedImportDestination.ExistingSemester(active, SharedSemesterStrategy.OVERWRITE_SEMESTER))
        targets.forEach { destination ->
            val request = verified.importRequest(destination, selectedKeys)
            assertEquals(destination, request.destination)
            assertEquals(verified.digest, request.payloadSha256)
            val schedule = (request.payload as SharedImportPayload.Timetable).schedule
            assertEquals("c2", schedule.courses.single().key)
            assertEquals(0L, schedule.courses.single().course.id)
            assertEquals("c2", schedule.occurrenceOverrides.single().courseKey)
            assertTrue(schedule.policy.occurrenceOverrides.isEmpty())
        }
        val onlySchool = verified.importRequest(SharedImportDestination.ExistingSemester(active,
            SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE), emptySet())
        assertTrue(onlySchool.payload is SharedImportPayload.SchoolConfig)
        assertThrows(IllegalArgumentException::class.java) { verified.importRequest(targets.last(), emptySet()) }
        val school = read(DawnShareType.SCHOOL_CONFIG, fixture())
        assertThrows(IllegalArgumentException::class.java) { school.importRequest(targets.last(), setOf("c2")) }
    }

    @Test fun emptyFullPackageCreatesEmptyTargetsAndDoesNotAllowEmptyReplacement() {
        val base = fixture()
        val empty = base.copy(courses = emptyList(), policy = base.policy.copy(occurrenceOverrides = emptyList()))
        val share = read(DawnShareType.TIMETABLE, empty)
        val newTargets = listOf(SharedImportDestination.NewProfile("Empty"), SharedImportDestination.NewSemester(48, active.profileUuid))
        newTargets.forEach { target ->
            val request = share.importRequest(target, emptySet())
            assertEquals(target, request.destination)
            assertTrue((request.payload as SharedImportPayload.Timetable).schedule.courses.isEmpty())
        }
        listOf(SharedSemesterStrategy.MERGE_SELECTED_COURSES, SharedSemesterStrategy.OVERWRITE_SEMESTER).forEach { strategy ->
            assertThrows(IllegalArgumentException::class.java) {
                share.importRequest(SharedImportDestination.ExistingSemester(active, strategy), emptySet())
            }
        }
    }

    @Test fun legacyCourseWeeksArePreservedInExportsAndOlderFiles() {
        val base = fixture()
        val legacy = base.copy(semester = base.semester.copy(weekCount = 12))
        val exported = DawnSharePayloads.timetable(DawnShareType.TIMETABLE, legacy, "School")
        assertEquals(20, exported.getAsJsonObject("semester").get("weekCount").asInt)

        exported.getAsJsonObject("semester").addProperty("weekCount", 12)
        val share = DawnShareCodec.decode(DawnShareCodec.encode(DawnShareType.TIMETABLE, exported, start).inputStream())
        val converted = share.importRequest(SharedImportDestination.NewProfile("Restored"), setOf("c1", "c2"))
        val schedule = (converted.payload as SharedImportPayload.Timetable).schedule
        assertEquals(20, schedule.semester.weekCount)
        assertEquals(listOf(20, 20), schedule.courses.map { it.course.endWeek })
    }

    @Test fun schoolConfigurationRetainsMultiDaySuspensionAndMovedTeachingDay() {
        val base = fixture()
        val rules = listOf(TeachingDayOverride(day.plusDays(1), day.plusDays(2)),
            TeachingDayOverride(day.plusDays(4), teachingDate = day.plusDays(3), moveOriginal = true))
        val share = read(DawnShareType.SCHOOL_CONFIG, base.copy(policy = base.policy.copy(teachingDayOverrides = rules)))
        val request = share.importRequest(SharedImportDestination.ExistingSemester(active,
            SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE), emptySet())
        val policy = (request.payload as SharedImportPayload.SchoolConfig).policy
        assertEquals(rules, policy.teachingDayOverrides)
        assertTrue(policy.occurrenceOverrides.isEmpty())
    }

    @Test fun protectedFileRoundTripsWithFreshSaltAndNonce() {
        val normal = plainFixture()
        val passphrase = "教学-only passphrase 27".toCharArray()
        val one = DawnShareProtection.protect(normal, passphrase)
        val two = DawnShareProtection.protect(normal, passphrase)
        assertFalse(one.copyOfRange(13, 29).contentEquals(two.copyOfRange(13, 29)))
        assertFalse(one.copyOfRange(29, 41).contentEquals(two.copyOfRange(29, 41)))
        val pending = DawnShareProtection.read(one.inputStream()) as DawnShareRead.Locked
        val opened = DawnShareProtection.unlock(pending, passphrase)
        val plain = DawnShareCodec.decode(normal.inputStream())
        assertEquals(plain.packageId, opened.packageId)
        assertEquals(plain.digest, opened.digest)
        assertEquals(plain.payload(), opened.payload())
    }

    @Test fun wrongPasswordProducesNoPackageAndAllowsRetry() {
        val passphrase = "synthetic passphrase".toCharArray()
        val sealed = DawnShareProtection.protect(plainFixture(), passphrase)
        val pending = DawnShareProtection.read(sealed.inputStream()) as DawnShareRead.Locked
        val failure = assertThrows(DawnShareException::class.java) {
            DawnShareProtection.unlock(pending, "wrong fixture password".toCharArray())
        }
        assertEquals(DawnShareError.PROTECTION_AUTH, failure.reason)
        assertEquals(DawnShareType.TIMETABLE, DawnShareProtection.unlock(pending, passphrase).type)
    }

    @Test fun modifiedCiphertextAndAuthenticationHeaderAreRejected() {
        val passphrase = "synthetic passphrase".toCharArray()
        val sealed = DawnShareProtection.protect(plainFixture(), passphrase)
        listOf(sealed.lastIndex, 13, 29).forEach { changed ->
            val modified = sealed.copyOf().apply { this[changed] = (this[changed].toInt() xor 1).toByte() }
            val pending = DawnShareProtection.read(modified.inputStream()) as DawnShareRead.Locked
            val failure = assertThrows(DawnShareException::class.java) { DawnShareProtection.unlock(pending, passphrase) }
            assertEquals(DawnShareError.PROTECTION_AUTH, failure.reason)
        }
    }

    @Test fun invalidKdfCostAndOversizedProtectedFilesStopBeforeUnlock() {
        val sealed = DawnShareProtection.protect(plainFixture(), "synthetic passphrase".toCharArray())
        val highCost = sealed.copyOf()
        java.nio.ByteBuffer.wrap(highCost).putInt(9, Int.MAX_VALUE)
        val invalid = assertThrows(DawnShareException::class.java) { DawnShareProtection.read(highCost.inputStream()) }
        assertEquals(DawnShareError.INVALID, invalid.reason)
        val oversized = sealed.copyOf(DawnShareCodec.MAX_FILE_BYTES + 58)
        val error = assertThrows(DawnShareException::class.java) { DawnShareProtection.read(oversized.inputStream()) }
        assertEquals(DawnShareError.TOO_LARGE, error.reason)
    }

    @Test fun plainGzipAndPlainJsonUseSameFileEntry() {
        val gzip = plainFixture()
        val json = GZIPInputStream(gzip.inputStream()).use { it.readBytes() }
        val gzipResult = DawnShareProtection.read(gzip.inputStream()) as DawnShareRead.Ready
        val jsonResult = DawnShareProtection.read(json.inputStream()) as DawnShareRead.Ready
        assertEquals(gzipResult.verified.digest, jsonResult.verified.digest)
    }

    private fun plainFixture() = DawnShareCodec.encode(DawnShareType.TIMETABLE,
        DawnSharePayloads.timetable(DawnShareType.TIMETABLE, fixture(), "School"), start)

    private fun fixture(): ScheduleSnapshot = ScheduleSnapshot(active, ScopeRevision("generation", 1),
        Semester(active.semesterId, 48, "Fall", start.toEpochMilli(), 20), listOf(
            Course(id = 123456, semesterId = active.semesterId, name = "History", dayOfWeek = 1, startSection = 1,
                duration = 1, startWeek = 1, endWeek = 20),
            Course(id = 923456, semesterId = active.semesterId, name = "English", dayOfWeek = 2, startSection = 2,
                duration = 1, startWeek = 1, endWeek = 20, note = "personal-note"),
        ), CourseCalendarPolicy(occurrenceOverrides = listOf(CourseOccurrenceOverride("private-adjustment", 923456,
            day.plusDays(1), day.plusDays(3)))), zone,
        listOf(SectionTime("8:00", "8:45"), SectionTime("09:00", "09:45")), day, day, emptyList())

    private fun read(type: DawnShareType, snapshot: ScheduleSnapshot, selection: Set<Long> = emptySet()): VerifiedDawnShare =
        DawnShareCodec.decode(DawnShareCodec.encode(type, DawnSharePayloads.timetable(type, snapshot, "School", selection),
            start).inputStream())

    private fun assertError(reason: DawnShareError, input: java.io.InputStream) =
        assertEquals(reason, assertThrows(DawnShareException::class.java) { DawnShareCodec.decode(input) }.reason)
}
