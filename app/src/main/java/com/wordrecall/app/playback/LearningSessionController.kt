package com.wordrecall.app.playback

/** Pure playback state machine. UI/service adapters execute audio but never own cursor logic. */
enum class SessionStatus { IDLE, PLAYING, PAUSED, FINISHED }
data class SessionSnapshot(
    val queue: List<ScheduledWord> = emptyList(),
    val queueIndex: Int = 0,
    val stepIndex: Int = 0,
    val status: SessionStatus = SessionStatus.IDLE
) {
    val current: ScheduledWord? get() = queue.getOrNull(queueIndex)
}

class LearningSessionController(private val engine: RecallEngine) {
    fun start(queue: List<ScheduledWord>): SessionSnapshot = if (queue.isEmpty()) SessionSnapshot(status = SessionStatus.FINISHED)
        else SessionSnapshot(queue = queue, status = SessionStatus.PLAYING)

    fun pause(state: SessionSnapshot) = if (state.status == SessionStatus.PLAYING) state.copy(status = SessionStatus.PAUSED) else state
    fun resume(state: SessionSnapshot) = if (state.status == SessionStatus.PAUSED) state.copy(status = SessionStatus.PLAYING) else state

    /** Replay means replay this exact step, not restart the whole word or queue. */
    fun replayStep(state: SessionSnapshot): SessionSnapshot = state

    fun nextStep(state: SessionSnapshot): SessionSnapshot {
        val current = state.current ?: return state
        val lastStep = engine.stepsFor(current.word).lastIndex
        if (state.stepIndex < lastStep) return state.copy(stepIndex = state.stepIndex + 1)
        return nextWord(state)
    }

    fun previousStep(state: SessionSnapshot): SessionSnapshot {
        if (state.stepIndex > 0) return state.copy(stepIndex = state.stepIndex - 1)
        if (state.queueIndex <= 0) return state
        val previousIndex = state.queueIndex - 1
        val previous = state.queue[previousIndex]
        return state.copy(queueIndex = previousIndex, stepIndex = engine.stepsFor(previous.word).lastIndex)
    }

    fun skipWord(state: SessionSnapshot): SessionSnapshot = nextWord(state)

    fun checkpoint(state: SessionSnapshot): PlaybackCursor? {
        val current = state.current ?: return null
        return PlaybackCursor(current.word.id, state.stepIndex, current.dueCycle)
    }

    /** Restore only when the stable word ID and review cycle both match. */
    fun restore(queue: List<ScheduledWord>, cursor: PlaybackCursor, paused: Boolean = true): SessionSnapshot? {
        val index = queue.indexOfFirst { it.word.id == cursor.wordId && it.dueCycle == cursor.cycle }
        if (index < 0) return null
        val maxStep = engine.stepsFor(queue[index].word).lastIndex
        if (cursor.stepIndex !in 0..maxStep) return null
        return SessionSnapshot(queue, index, cursor.stepIndex, if (paused) SessionStatus.PAUSED else SessionStatus.PLAYING)
    }

    private fun nextWord(state: SessionSnapshot): SessionSnapshot = if (state.queueIndex >= state.queue.lastIndex)
        state.copy(status = SessionStatus.FINISHED)
    else state.copy(queueIndex = state.queueIndex + 1, stepIndex = 0)
}
