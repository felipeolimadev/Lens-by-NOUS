package com.nous.camera.next.capture

/** Pure session reducer. Android backend must dispatch on one camera executor,
 * run effects in order, close stale callback resources and schedule timeout events.
 * This reducer is not itself a physical camera session.
 */
enum class Phase { CLOSED, OPENING, CONFIGURING, PREVIEW, CAPTURING, CLOSING, FAILED }

data class SessionState(
    val generation: Long = 0,
    val phase: Phase = Phase.CLOSED,
    val cameraId: String? = null,
    val deadlineNs: Long? = null,
    val failure: String? = null,
    val pendingCameraId: String? = null,
    val captureSequence: Long = 0,
)

sealed interface SessionEvent {
    data class Open(val cameraId: String) : SessionEvent
    data object Close : SessionEvent
    sealed interface Callback : SessionEvent { val generation: Long }
    data class Opened(override val generation: Long) : Callback
    data class Configured(override val generation: Long) : Callback
    data class CaptureFinished(override val generation: Long, val sequence: Long) : Callback
    data class Closed(override val generation: Long) : Callback
    data class Error(override val generation: Long, val reason: String) : Callback
    data class Timeout(override val generation: Long, val expectedDeadlineNs: Long) : Callback
    data object Shutter : SessionEvent
}

sealed interface SessionEffect {
    data class OpenDevice(val cameraId: String, val generation: Long) : SessionEffect
    data class Configure(val generation: Long) : SessionEffect
    data class Capture(val generation: Long, val sequence: Long) : SessionEffect
    data class CloseResources(val generation: Long) : SessionEffect
    data class DiscardCallback(val generation: Long) : SessionEffect
    data class ScheduleTimeout(val generation: Long, val deadlineNs: Long) : SessionEffect
    data class ReportFailure(val reason: String) : SessionEffect
}

data class Transition(val state: SessionState, val effects: List<SessionEffect> = emptyList())

class SessionMachine(private val timeoutNs: Long) {
    init { require(timeoutNs > 0) }
    fun reduce(s: SessionState, event: SessionEvent, nowNs: Long): Transition {
        require(nowNs >= 0)
        fun ignored() = Transition(s)
        fun discard(g: Long) = Transition(s, listOf(SessionEffect.DiscardCallback(g)))
        fun deadline() = Math.addExact(nowNs, timeoutNs)
        fun timed(next: SessionState, effect: SessionEffect): Transition {
            val d = deadline()
            return Transition(next.copy(deadlineNs = d), listOf(effect, SessionEffect.ScheduleTimeout(next.generation, d)))
        }
        fun begin(id: String): Transition {
            require(id.isNotBlank())
            val g = Math.addExact(s.generation, 1)
            return timed(SessionState(g, Phase.OPENING, id), SessionEffect.OpenDevice(id, g))
        }
        fun closing(pending: String?, reason: String? = null): Transition {
            val t = timed(s.copy(phase = Phase.CLOSING, pendingCameraId = pending, failure = reason),
                SessionEffect.CloseResources(s.generation))
            return if (reason == null) t else t.copy(effects = t.effects + SessionEffect.ReportFailure(reason))
        }
        if (event is SessionEvent.Callback && event.generation != s.generation) return discard(event.generation)
        return when (event) {
            is SessionEvent.Open -> {
                require(event.cameraId.isNotBlank())
                when (s.phase) {
                    Phase.CLOSED -> begin(event.cameraId)
                    Phase.FAILED -> ignored() // cleanup uncertainty: explicit backend reset required
                    Phase.CLOSING -> Transition(s.copy(pendingCameraId = event.cameraId))
                    else -> if (s.cameraId == event.cameraId) ignored() else closing(event.cameraId)
                }
            }
            SessionEvent.Close -> when (s.phase) {
                Phase.CLOSED -> ignored()
                Phase.CLOSING -> Transition(s.copy(pendingCameraId = null))
                Phase.FAILED -> closing(null, s.failure)
                else -> closing(null)
            }
            is SessionEvent.Opened -> if (s.phase == Phase.OPENING)
                timed(s.copy(phase = Phase.CONFIGURING), SessionEffect.Configure(s.generation))
                else discard(event.generation)
            is SessionEvent.Configured -> if (s.phase == Phase.CONFIGURING)
                Transition(s.copy(phase = Phase.PREVIEW, deadlineNs = null))
                else discard(event.generation)
            SessionEvent.Shutter -> if (s.phase == Phase.PREVIEW) {
                val seq = Math.addExact(s.captureSequence, 1)
                timed(s.copy(phase = Phase.CAPTURING, captureSequence = seq), SessionEffect.Capture(s.generation, seq))
            } else ignored()
            is SessionEvent.CaptureFinished -> if (s.phase == Phase.CAPTURING && event.sequence == s.captureSequence)
                Transition(s.copy(phase = Phase.PREVIEW, deadlineNs = null))
                else discard(event.generation)
            is SessionEvent.Closed -> if (s.phase == Phase.CLOSING) {
                val pending = s.pendingCameraId
                if (pending != null && s.failure == null) begin(pending)
                else Transition(SessionState(s.generation, Phase.CLOSED, failure = s.failure))
            } else discard(event.generation)
            is SessionEvent.Error -> if (s.phase == Phase.CLOSED || s.phase == Phase.FAILED || s.phase == Phase.CLOSING)
                discard(event.generation) else closing(null, event.reason)
            is SessionEvent.Timeout -> {
                if (s.deadlineNs != event.expectedDeadlineNs || nowNs < event.expectedDeadlineNs) ignored()
                else if (s.phase == Phase.CLOSING)
                    Transition(s.copy(phase = Phase.FAILED, deadlineNs = null, pendingCameraId = null, failure = "close_timeout"),
                        listOf(SessionEffect.ReportFailure("close_timeout")))
                else closing(null, "timeout_${s.phase.name.lowercase()}")
            }
        }
    }
}
