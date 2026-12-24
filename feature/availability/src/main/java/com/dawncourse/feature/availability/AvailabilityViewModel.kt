package com.dawncourse.feature.availability

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityCell
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AvailabilitySource(
    val scope: ScheduleScope,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    val deviceZone: ZoneId,
    val fallbackSectionTimes: List<SectionTime>,
    val expiresAt: Instant,
)

data class AvailabilityMember(val id: String, val name: String, val profile: AvailabilityProfile)

enum class AvailabilityFailure { SOURCE, LIMIT }

data class AvailabilityWorkspace(
    val local: AvailabilityProfile? = null,
    val members: List<AvailabilityMember> = emptyList(),
    val cells: List<AvailabilityCell> = emptyList(),
    val commonFree: List<AvailabilityInterval> = emptyList(),
    val ownBlocked: Set<AvailabilityInterval> = emptySet(),
    val zone: ZoneId = ZoneId.systemDefault(),
    val nextExpiry: Instant? = null,
    val evaluatedAt: Instant = Instant.EPOCH,
    val loading: Boolean = false,
    val failure: AvailabilityFailure? = null,
)

private data class PersonalBlock(val scope: ScheduleScope, val interval: AvailabilityInterval)

@HiltViewModel
class AvailabilityViewModel @Inject constructor(private val repository: ScheduleSnapshotRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(AvailabilityWorkspace())
    val state = mutableState.asStateFlow()
    private var source: AvailabilitySource? = null
    private var read: Job? = null
    private var compute: Job? = null
    private var personal = emptySet<PersonalBlock>()

    fun load(source: AvailabilitySource) {
        this.source = source
        read?.cancel()
        compute?.cancel()
        mutableState.update { it.copy(local = null, cells = emptyList(), commonFree = emptyList(), ownBlocked = emptySet(),
            nextExpiry = null, loading = true, failure = null) }
        read = viewModelScope.launch {
            try {
                require(ChronoUnit.DAYS.between(source.firstDate, source.lastDate) in 0..90)
                val snapshot = repository.readSnapshot(source.scope, source.firstDate.minusDays(1), source.lastDate,
                    source.deviceZone, source.fallbackSectionTimes).getOrThrow()
                val local = withContext(Dispatchers.Default) {
                    Availability.fromSnapshot(snapshot, source.firstDate, source.lastDate, source.expiresAt)
                }
                val blocked = ownBlocks(source.scope)
                mutableState.update { it.copy(local = local.withPersonalUnavailable(blocked.toList()),
                    ownBlocked = blocked, zone = snapshot.effectiveZoneId, loading = false) }
                recompute()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.update { it.copy(loading = false, failure = AvailabilityFailure.SOURCE) }
            }
        }
    }

    fun setMembers(members: List<AvailabilityMember>) {
        if (members.size >= Availability.MAX_MEMBERS || members.any { it.id.isBlank() } ||
            members.distinctBy { it.id }.size != members.size) {
            mutableState.update { it.copy(failure = AvailabilityFailure.LIMIT) }
            return
        }
        mutableState.update { it.copy(members = members.toList(), failure = it.failure.takeUnless { reason -> reason == AvailabilityFailure.LIMIT }) }
        recompute()
    }

    fun toggleUnavailable(interval: AvailabilityInterval) {
        val scope = source?.scope ?: return
        val local = mutableState.value.local ?: return
        if (interval.intersection(local.coverage) != interval) return
        val block = PersonalBlock(scope, interval)
        personal = if (block in personal) personal - block else personal + block
        val blocked = ownBlocks(scope)
        mutableState.update { it.copy(local = local.withPersonalUnavailable(blocked.toList()), ownBlocked = blocked) }
        recompute()
    }

    fun recompute() {
        compute?.cancel()
        val snapshot = mutableState.value
        val local = snapshot.local ?: return
        compute = viewModelScope.launch {
            val now = Instant.now()
            val profiles = listOf(local) + snapshot.members.map { it.profile }
            val result = withContext(Dispatchers.Default) {
                val slots = Availability.heatmapSlots(local.coverage)
                if (profiles.size >= 2) {
                    Availability.heatmap(profiles, slots, now) to Availability.commonFree(profiles, local.coverage, now)
                } else {
                    slots.map { AvailabilityCell(it, 0, 0, 0) } to emptyList()
                }
            }
            val nextExpiry = profiles.map { it.expiresAt }.filter { it > now }.minOrNull()
            mutableState.update { it.copy(cells = result.first, commonFree = result.second, evaluatedAt = now, nextExpiry = nextExpiry) }
        }
    }

    private fun ownBlocks(scope: ScheduleScope): Set<AvailabilityInterval> =
        personal.filter { it.scope == scope }.mapTo(mutableSetOf()) { it.interval }
}
