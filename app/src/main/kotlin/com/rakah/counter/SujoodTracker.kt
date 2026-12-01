package com.rakah.counter

/**
 * Turns per-frame camera signals into sujood counts. Phone lies flat, face-up,
 * under the chest area.
 *
 * view: similarity of the current view to the remembered empty view (1 = clear, 0 = blocked)
 * face: width of the largest face as a fraction of the frame (0 = no face)
 *
 *  standing  → view mostly clear, face far (small) or not seen
 *  ruku      → face visible, medium
 *  sujood    → view blocked by your body, face NOT visible
 *  sitting   → face visible and close (bigger than standing), view partly blocked
 */
class SujoodTracker {

    enum class State { UP, DOWN }

    interface Listener {
        fun onSujood(total: Int)
        /** Sat down after a rak'ah where you should have stood up. */
        fun onUnexpectedSit()
    }

    // Tunable thresholds.
    var blockedBelow = 0.35f     // view similarity below this = blocked
    var clearAbove = 0.55f       // view similarity above this = clear again
    var sitView = 0.65f          // partly blocked view (sitting) below this
    var sitFace = 0.11f          // a face at least this big = close = sitting

    var expectedRakahs = 4
    var listener: Listener? = null

    var state = State.UP; private set
    var view = 1f; private set
    var face = 0f; private set
    var sujoodCount = 0; private set
    var sittingNow = false; private set
    var watchingSit = false; private set

    val completedRakahs get() = sujoodCount / 2
    val done get() = completedRakahs >= expectedRakahs
    /** Rak'ah number to show (1-based), capped at the prayer's total. */
    val currentRakah get() = minOf(completedRakahs + 1, expectedRakahs)
    /**
     * Rak'ahs after which you were seen standing up again. The number on screen only
     * moves on when you stand, so sitting after rak'ah 3 still shows ٣, not ٤.
     * The last rak'ah shows as soon as its second sujood is done.
     */
    var confirmedRakahs = 0; private set
    // Shown right away when you come up from the 2nd sujood (no waiting to stand).
    // confirmedRakahs is still tracked, for the recordings.
    val displayRakah get() = currentRakah

    /** Nothing is counted until you have stood clear of the phone after placing it. */
    var armed = false; private set

    // View-similarity history for the test-mode graph.
    val history = FloatArray(240)
    var historyPos = 0; private set

    private var pendingSince = -1L
    private var downSince = 0L
    private var sitWatchStart = 0L
    private var sittingSince = -1L
    private var clearSince = -1L
    private var standSince = -1L

    fun reset() {
        state = State.UP; sujoodCount = 0; confirmedRakahs = 0; pendingSince = -1L
        watchingSit = false; sittingSince = -1L
        disarm()
    }

    /** Called when the phone is (re)placed: wait until you stand clear again. */
    fun disarm() { armed = false; clearSince = -1L; if (state == State.DOWN) state = State.UP }

    /** Manual correction: +1 rak'ah. */
    fun adjustRakah(delta: Int) {
        sujoodCount = (sujoodCount + 2 * delta).coerceAtLeast(0)
        confirmedRakahs = completedRakahs
        watchingSit = false
    }

    fun process(t: Long, viewSim: Float, faceFrac: Float) {
        face = faceFrac
        if (viewSim.isNaN()) return
        view = view * 0.5f + viewSim * 0.5f
        history[historyPos] = view
        historyPos = (historyPos + 1) % history.size
        val faceVisible = faceFrac > 0f

        // Standing clear = view open and no close face.
        val standingNow = view > 0.75f && face < sitFace
        if (!armed) {
            if (standingNow) { if (clearSince < 0) clearSince = t; if (t - clearSince >= 1500) armed = true }
            else clearSince = -1
            return
        }
        if (state == State.UP && confirmedRakahs < completedRakahs && !done) {
            if (standingNow) {
                if (standSince < 0) standSince = t
                if (t - standSince >= 1200) confirmedRakahs = completedRakahs
            } else standSince = -1
        }

        when (state) {
            State.UP -> {
                val down = view < blockedBelow && !faceVisible
                if (down) {
                    if (pendingSince < 0) pendingSince = t
                    if (t - pendingSince >= 400) {
                        state = State.DOWN; downSince = pendingSince; pendingSince = -1
                        watchingSit = false
                        // A new sujood means you must have stood up in between.
                        confirmedRakahs = completedRakahs
                    }
                } else pendingSince = -1
                updateSitWatch(t)
            }
            State.DOWN -> {
                val up = view > clearAbove || faceVisible
                if (up) {
                    if (pendingSince < 0) pendingSince = t
                    if (t - pendingSince >= 300) {
                        val duration = pendingSince - downSince
                        state = State.UP; pendingSince = -1
                        if (duration >= 800) onSujoodEnded(t)
                    }
                } else pendingSince = -1
            }
        }
    }

    private fun onSujoodEnded(t: Long) {
        sujoodCount++
        listener?.onSujood(sujoodCount)
        if (sujoodCount % 2 == 0) {
            val k = completedRakahs
            val shouldSit = (k == 2 && expectedRakahs > 2) || k >= expectedRakahs
            if (!shouldSit) { watchingSit = true; sitWatchStart = t; sittingSince = -1 }
        }
    }

    /** After rak'ah 1 or 3 you should stand up. Still sitting after 5 s → alert. */
    private fun updateSitWatch(t: Long) {
        sittingNow = face >= sitFace || (view < sitView && view >= blockedBelow)
        if (!watchingSit) return
        if (t - sitWatchStart > 15_000) { watchingSit = false; return }
        if (sittingNow) {
            if (sittingSince < 0) sittingSince = t
            if (t - sittingSince >= 5000) { watchingSit = false; listener?.onUnexpectedSit() }
        } else sittingSince = -1
    }
}
