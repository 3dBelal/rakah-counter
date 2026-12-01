package com.rakah.counter

import kotlin.math.hypot

/** One detected face: size = width as a fraction of the frame; x, y = its center (0..1),
 *  always in the camera's fixed orientation so positions can be compared over time. */
data class FaceObs(val size: Float, val x: Float, val y: Float)

/**
 * Turns per-frame camera signals into sujood counts. Phone lies flat, face-up.
 *
 * view: similarity of the current view to the remembered empty view (1 = clear, 0 = blocked)
 * faces: all faces the detector found in this frame
 *
 * Calibration: every prayer starts standing. Once the phone lies flat and you have stood
 * clear of it, the app must SEE your face at standing size a few times. It then remembers
 * how big your face looks standing (standFace), how open the view is (standView), and
 * WHERE your face is in the picture. From then on it only follows the face near that spot,
 * so other people (e.g. in jama'ah) are ignored. Everything is judged relative to this:
 *
 *  standing → view clear, face about standFace (or not seen)
 *  ruku     → face visible and close; never counted as sujood
 *  sujood   → view blocked by your body, no face seen recently
 *  sitting  → your face clearly bigger than standFace (closer to the phone)
 */
class SujoodTracker {

    enum class State { UP, DOWN }

    interface Listener {
        fun onSujood(total: Int)
        /** Sat down after a rak'ah where you should have stood up. */
        fun onUnexpectedSit()
        /** Standing calibration finished; counting starts. */
        fun onCalibrated(standFace: Float) {}
    }

    // Tunable thresholds.
    // Sujood/clear lines are set by calibration: a fraction of your standing view.
    var blockK = 0.70f           // sujood = view below 70% of your standing view…
    var clearK = 0.85f           // …and back up above 85% of it
    var blockedBelow = 0.62f; private set
    var clearAbove = 0.78f; private set
    var sitRatio = 1.4f          // face this many times bigger than when standing = sitting
    var sitMin = 0.14f           // …and at least this big (your sitting face measured 0.17–0.23)
    var maxFace = 0.38f          // bigger than any real face seen from the floor = false detection (e.g. folded arms)
    var leanFace = 0.30f         // a face this close during calibration = still leaning over the phone
    var standMaxFace = 0.20f     // faces up to this size count as "you, standing" during calibration
    var calibFacesNeeded = 3     // standing-size face sightings needed before calibrating
    var lockRadius = 0.30f       // only follow faces within this distance of your face position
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

    /** Learned at the start of each prayer. */
    var standFace = 0.11f; private set
    var standView = 0.9f; private set
    var userX = -1f; private set          // where your face is in the picture (-1 = not known yet)
    var userY = -1f; private set
    var calibrated = false; private set
    /** Standing-size face sightings so far in this calibration (test-mode display). */
    val calibSightings get() = calibFaces.size

    val completedRakahs get() = sujoodCount / 2
    val done get() = completedRakahs >= expectedRakahs
    /** Rak'ah number to show (1-based), capped at the prayer's total. */
    val currentRakah get() = minOf(completedRakahs + 1, expectedRakahs)
    /** Rak'ahs after which you were seen standing again. */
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
        if (manual) endsWithTashahhud(currentRakah) || done     // manual: a reminder for that whole rak'ah
        else (sujoodCount % 2 == 1 && endsWithTashahhud(completedRakahs + 1)) || inTashahhud || done

    /**
     * Manual mode (swipe down): no camera. You tap after each rak'ah. For the dark (Fajr)
     * or anywhere the camera can't see you.
     */
    var manual = false
        set(v) { field = v; if (v) { armed = false; restartCalibration(); if (state == State.DOWN) state = State.UP } }

    /** Why calibration is still waiting, for the line under the number. */
    enum class Waiting { NOT_FLAT, STEP_BACK, LOOKING_FOR_FACE, MEASURING }
    var waiting = Waiting.NOT_FLAT; private set

    /** Shown right away when you come up from the 2nd sujood, except during the middle tashahhud. */
    val displayRakah get() = if (inTashahhud) 2 else currentRakah

    /** Set by the activity from the motion sensor: calibration only runs while the phone lies flat. */
    var phoneFlat = false

    enum class Phase { WAITING, CALIBRATING, READY }
    val phase get() = when { armed || manual -> Phase.READY; calibStart >= 0 -> Phase.CALIBRATING; else -> Phase.WAITING }

    /** Nothing is counted until you have been seen standing and calibrated. */
    @Volatile var armed = false; private set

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
    private val calibFaces = ArrayList<FaceObs>()
    private val calibViews = ArrayDeque<Float>()

    fun reset() {
        state = State.UP; sujoodCount = 0; confirmedRakahs = 0; pendingSince = -1L
        watchingSit = false; sittingSince = -1L
        disarm()
    }

    /** Called when the phone is (re)placed or lifted: wait until you're seen standing, then calibrate again. */
    fun disarm() {
        armed = false; calibrated = false; restartCalibration()
        userX = -1f; userY = -1f                 // you may stand somewhere else relative to the phone now
        if (state == State.DOWN) state = State.UP
    }

    private fun restartCalibration() {
        clearSince = -1L; calibStart = -1L; calibFaces.clear(); calibViews.clear()
    }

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

    /**
     * Which face is yours? Once your position is known: the one nearest to it, and only if
     * it's within lockRadius (anyone else is ignored). Before that: the biggest plausible one.
     */
    private fun pickFace(faces: List<FaceObs>): FaceObs? {
        val valid = faces.filter { it.size > 0f && it.size <= maxFace }      // bigger = false detection
        if (valid.isEmpty()) return null
        if (userX < 0f) return valid.maxByOrNull { it.size }
        val best = valid.minByOrNull { hypot(it.x - userX, it.y - userY) } ?: return null
        return if (hypot(best.x - userX, best.y - userY) <= lockRadius) best else null
    }

    fun process(t: Long, viewSim: Float, faces: List<FaceObs>) {
        if (manual) return
        val mine = pickFace(faces)
        face = mine?.size ?: 0f
        if (mine != null) {
            lastFaceAt = t
            if (userX >= 0f) {                   // follow small shifts (standing → sitting, ruku)
                userX += (mine.x - userX) * 0.05f; userY += (mine.y - userY) * 0.05f
            }
        }
        if (viewSim.isNaN()) return
        view = view * 0.5f + viewSim * 0.5f
        history[historyPos] = view
        historyPos = (historyPos + 1) % history.size

        if (!armed) { calibrate(t, faces); return }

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
     * Before counting: the phone must lie flat and nothing may lean over it. Then the app
     * has to see your face at standing size a few times (at least 1.5 s of watching).
     * Until then it keeps waiting, and the screen edges stay red.
     */
    private fun calibrate(t: Long, faces: List<FaceObs>) {
        if (!phoneFlat) { waiting = Waiting.NOT_FLAT; restartCalibration(); return }
        val clear = view > 0.75f
        val leaning = faces.any { it.size > leanFace && it.size <= maxFace }
        if (calibStart < 0) {
            waiting = if (clear && !leaning) Waiting.LOOKING_FOR_FACE else Waiting.STEP_BACK
            if (clear && !leaning) { if (clearSince < 0) clearSince = t; if (t - clearSince >= 600) calibStart = t }
            else clearSince = -1
            return
        }
        if (!clear || leaning) { waiting = Waiting.STEP_BACK; restartCalibration(); return }   // moved or leaning in: start over
        faces.filter { it.size > 0f && it.size <= standMaxFace }.maxByOrNull { it.size }?.let { calibFaces.add(it) }
        waiting = if (calibFaces.isEmpty()) Waiting.LOOKING_FOR_FACE else Waiting.MEASURING
        calibViews.addLast(view); if (calibViews.size > 40) calibViews.removeFirst()
        if (t - calibStart >= 1500 && calibFaces.size >= calibFacesNeeded) {
            standFace = calibFaces.map { it.size }.sorted()[calibFaces.size / 2]
            userX = calibFaces.map { it.x }.sorted()[calibFaces.size / 2]
            userY = calibFaces.map { it.y }.sorted()[calibFaces.size / 2]
            standView = calibViews.sorted()[calibViews.size / 2]
            blockedBelow = standView * blockK
            clearAbove = standView * clearK
            calibrated = true; armed = true
            listener?.onCalibrated(standFace)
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
