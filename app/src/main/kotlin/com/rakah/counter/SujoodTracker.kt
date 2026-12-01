package com.rakah.counter

/**
 * Turns per-frame camera signals into sujood counts. Phone lies flat, face-up.
 *
 * view: similarity of the current view to the remembered empty view (1 = clear, 0 = blocked)
 * face: width of the largest face as a fraction of the frame (0 = no face)
 *
 * Calibration: every prayer starts standing. Once you have stood clear of the phone,
 * the app watches you for a moment and remembers how big your face looks when you
 * stand (standFace). Everything after is judged relative to that:
 *
 *  standing → view clear, face about standFace (or not seen)
 *  ruku     → face visible and close; never counted as sujood
 *  sujood   → view blocked by your body, no face seen recently
 *  sitting  → face clearly bigger than standFace (closer to the phone)
 */
class SujoodTracker {

    enum class State { UP, DOWN }

    interface Listener {
        fun onSujood(total: Int)
        /** Sat down after a rak'ah where you should have stood up. */
        fun onUnexpectedSit()
        /** Standing calibration finished; counting starts. */
        fun onCalibrated(standFace: Float, fromFace: Boolean) {}
    }

    // Tunable thresholds.
    // Sujood/clear lines are set by calibration: a fraction of your standing view.
    // (In the first recording standing was ~0.9, sujood plateaued at 0.43–0.50, ruku stayed ~0.85+.)
    var blockK = 0.70f           // sujood = view below 70% of your standing view…
    var clearK = 0.85f           // …and back up above 85% of it
    var blockedBelow = 0.62f; private set
    var clearAbove = 0.78f; private set
    var sitRatio = 1.4f          // face this many times bigger than when standing = sitting
    var sitMin = 0.14f           // …and at least this big (your sitting face measured 0.17–0.23)
    var maxFace = 0.38f          // bigger than any real face seen from the floor = false detection (e.g. folded arms)
    var leanFace = 0.30f         // a face this close during calibration = still leaning over the phone
    var faceRecentMs = 500L      // a face seen this recently means you're not in sujood (ruku)
    var sitAlertMs = 2000L       // sitting this long after rak'ah 1 or 3 → vibrate
    // A real sujood lasted 1.4–2.7 s and dipped to 0.33–0.47 in the recordings; getting up
    // from tashahhud leaned over the phone for ~1.0 s down to only 0.54. These separate them:
    var minSujoodMs = 1250L
    var depthK = 0.60f           // the dip must go below 60% of your standing view

    var expectedRakahs = 4
    var listener: Listener? = null

    var state = State.UP; private set
    var view = 1f; private set
    var face = 0f; private set
    var sujoodCount = 0; private set
    var sittingNow = false; private set
    var watchingSit = false; private set

    /** Face size while standing, learned at the start of each prayer. */
    var standFace = 0.11f; private set
    var standView = 0.9f; private set
    var calibrated = false; private set

    val completedRakahs get() = sujoodCount / 2
    val done get() = completedRakahs >= expectedRakahs
    /** Rak'ah number to show (1-based), capped at the prayer's total. */
    val currentRakah get() = minOf(completedRakahs + 1, expectedRakahs)
    /** Rak'ahs after which you were seen standing again (kept for the recordings). */
    var confirmedRakahs = 0; private set
    /**
     * Middle tashahhud: after rak'ah 2 of a 3- or 4-rak'ah prayer you sit, so the screen
     * keeps ٢ (with "التشهد" under it) until you are seen standing, then shows ٣.
     */
    val inTashahhud get() = state == State.UP && completedRakahs == 2 && expectedRakahs > 2 && confirmedRakahs < 2
    /** Rak'ah k (1-based) ends with a tashahhud: the 2nd, and the last. */
    private fun endsWithTashahhud(k: Int) = (k == 2 && expectedRakahs > 2) || k == expectedRakahs
    /**
     * Show "التشهد" early: from the moment you rise from the FIRST sujood of a rak'ah that
     * ends with tashahhud (so you know before the second sujood), through the sitting,
     * until you stand up (middle) or for the rest of the prayer (last).
     */
    val showTashahhud get() =
        (sujoodCount % 2 == 1 && endsWithTashahhud(completedRakahs + 1)) || inTashahhud || done

    /** Shown right away when you come up from the 2nd sujood, except during the middle tashahhud. */
    val displayRakah get() = if (inTashahhud) 2 else currentRakah

    /** Set by the activity from the motion sensor: calibration only runs while the phone lies flat. */
    var phoneFlat = false

    enum class Phase { WAITING, CALIBRATING, READY }
    val phase get() = when { armed -> Phase.READY; calibStart >= 0 -> Phase.CALIBRATING; else -> Phase.WAITING }

    /** Nothing is counted until you have stood clear of the phone and been calibrated. */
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
    private var lastFaceAt = -1L
    private var dipMin = 1f
    private var calibStart = -1L
    private val calibFaces = ArrayList<Float>()
    private val calibViews = ArrayList<Float>()

    fun reset() {
        state = State.UP; sujoodCount = 0; confirmedRakahs = 0; pendingSince = -1L
        watchingSit = false; sittingSince = -1L
        disarm()
    }

    /** Called when the phone is (re)placed: wait until you stand clear, then calibrate again. */
    fun disarm() {
        armed = false; calibrated = false; clearSince = -1L; calibStart = -1L; calibFaces.clear(); calibViews.clear()
        if (state == State.DOWN) state = State.UP
    }

    /** Test builds only (demo command): jump to the middle tashahhud after rak'ah 2. */
    fun demoTashahhud() { state = State.UP; sujoodCount = 4; confirmedRakahs = 1 }
    /** Test builds only: rak'ah 2, risen from its first sujood. */
    fun demoFirstSujoodOfRakah2() { state = State.UP; sujoodCount = 3; confirmedRakahs = 1 }

    /** Manual correction: +1 rak'ah. */
    fun adjustRakah(delta: Int) {
        sujoodCount = (sujoodCount + 2 * delta).coerceAtLeast(0)
        confirmedRakahs = completedRakahs
        watchingSit = false
    }

    private fun isSitting() = face > 0f && face >= maxOf(standFace * sitRatio, sitMin)
    // Standing: view as open as when you calibrated, and no sitting-size face.
    private fun isStanding() = view > maxOf(0.75f, standView * 0.92f) && (face == 0f || face < maxOf(standFace * 1.35f, sitMin))

    /** Test mode: nudge the sujood line by hand. */
    fun nudgeBlock(d: Float) { blockK = (blockK + d).coerceIn(0.3f, 0.95f); blockedBelow = standView * blockK }

    private var rawFace = 0f

    fun process(t: Long, viewSim: Float, faceFrac: Float) {
        rawFace = faceFrac
        face = if (faceFrac > maxFace) 0f else faceFrac      // ignore impossible (false) faces
        if (face > 0f) lastFaceAt = t
        if (viewSim.isNaN()) return
        view = view * 0.5f + viewSim * 0.5f
        history[historyPos] = view
        historyPos = (historyPos + 1) % history.size

        if (!armed) { calibrate(t); return }

        sittingNow = isSitting()
        val faceRecent = lastFaceAt >= 0 && t - lastFaceAt < faceRecentMs

        if (state == State.UP && confirmedRakahs < completedRakahs && !done) {
            if (isStanding()) {
                if (standSince < 0) standSince = t
                if (t - standSince >= 1000) { confirmedRakahs = completedRakahs; standSince = -1 }
            } else standSince = -1
        }

        when (state) {
            State.UP -> {
                val down = view < blockedBelow && !faceRecent
                if (down) {
                    if (pendingSince < 0) pendingSince = t
                    if (t - pendingSince >= 400) {
                        state = State.DOWN; downSince = pendingSince; pendingSince = -1; dipMin = view
                        watchingSit = false
                        confirmedRakahs = completedRakahs     // a new sujood means you stood in between
                    }
                } else pendingSince = -1
                updateSitWatch(t)
            }
            State.DOWN -> {
                dipMin = minOf(dipMin, view)
                val up = view > clearAbove || face > 0f
                if (up) {
                    if (pendingSince < 0) pendingSince = t
                    if (t - pendingSince >= 300) {
                        val duration = pendingSince - downSince
                        state = State.UP; pendingSince = -1
                        if (duration >= minSujoodMs && dipMin <= standView * depthK) onSujoodEnded(t)
                    }
                } else pendingSince = -1
            }
        }
    }

    /**
     * Before counting: wait until you stand clear of the phone (1.5 s), then watch you
     * standing for 2.5 s and remember your face size. If no face is seen while standing,
     * keep the default.
     */
    private fun calibrate(t: Long) {
        val clear = view > 0.75f
        if (!phoneFlat) { calibStart = -1; clearSince = -1; calibFaces.clear(); calibViews.clear(); return }
        if (calibStart < 0) {
            if (clear) { if (clearSince < 0) clearSince = t; if (t - clearSince >= 600) calibStart = t }
            else clearSince = -1
            return
        }
        if (!clear || rawFace > leanFace) {   // moved or still leaning in: start over
            calibStart = -1; clearSince = -1; calibFaces.clear(); calibViews.clear(); return
        }
        if (face > 0f && face <= 0.2f) calibFaces.add(face)
        calibViews.add(view)
        if (t - calibStart >= 1500) {
            val fromFace = calibFaces.size >= 4
            if (fromFace) standFace = calibFaces.sorted()[calibFaces.size / 2]
            standView = calibViews.sorted()[calibViews.size / 2]
            blockedBelow = standView * blockK
            clearAbove = standView * clearK
            calibrated = true; armed = true
            listener?.onCalibrated(standFace, fromFace)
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

    /** After rak'ah 1 or 3 you should stand up. Sitting for sitAlertMs → alert right away. */
    private fun updateSitWatch(t: Long) {
        if (!watchingSit) return
        if (t - sitWatchStart > 12_000 || confirmedRakahs >= completedRakahs) { watchingSit = false; return }
        if (sittingNow) {
            if (sittingSince < 0) sittingSince = t
            if (t - sittingSince >= sitAlertMs) { watchingSit = false; listener?.onUnexpectedSit() }
        } else sittingSince = -1
    }
}
