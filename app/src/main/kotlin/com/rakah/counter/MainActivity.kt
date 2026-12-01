package com.rakah.counter

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.Sensor
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.util.Size
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

class MainActivity : ComponentActivity(), SujoodTracker.Listener, SensorEventListener {

    private val tag = "Rakah"
    private lateinit var view: CounterView
    private lateinit var prefs: SharedPreferences
    private val tracker = SujoodTracker()
    private val matcher = ViewMatcher()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private var lastLog = 0L
    private var lat = 41.01   // fallback: Istanbul, until GPS gives a fix
    private var lng = 28.98

    // Face search: a phone lying flat can see you at any angle, so try all 4 rotations
    // until a face is found, then stay on that rotation.
    @Volatile private var rotOffset = 0
    private var framesWithoutFace = 0

    private var recorder: BufferedWriter? = null
    private val video by lazy { PrayerVideo(File(filesDir, "video")) }
    /** Test builds record camera + tracking while praying (see PrayerVideo). */
    private val videoOn get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 && prefs.getBoolean("video", true)
    private var lastRec = 0L

    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.05f)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)   // tracking points for the recordings
                .build()
        )
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.CAMERA] == true) startCamera()
            else { view.status = "الكاميرا مطلوبة"; view.invalidate() }
            if (result[Manifest.permission.ACCESS_COARSE_LOCATION] == true) updateLocation()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("rakah", Context.MODE_PRIVATE)
        lat = prefs.getFloat("lat", lat.toFloat()).toDouble()
        lng = prefs.getFloat("lng", lng.toFloat()).toDouble()
        tracker.listener = this

        view = CounterView(this)
        view.tracker = tracker
        view.theme = THEMES[prefs.getInt("theme", 0).coerceIn(0, THEMES.size - 1)]
        view.brightness = prefs.getFloat("brightness", 0.1f)
        val quran = runCatching { Typeface.createFromAsset(assets, "fonts/AmiriQuran.ttf") }.getOrNull() ?: Typeface.SERIF
        adhkar = AdhkarView(this, quran).apply { onClose = { closeAdhkar() } }
        setContentView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(adhkar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (adhkar.visibility == View.VISIBLE) closeAdhkar() else finish()
            }
        })

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyBrightness()
        WindowCompat.getInsetsController(window, view).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setupTouch()
        newSession()

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            startCamera(); updateLocation()
        } else permissionLauncher.launch(needed)
    }

    private lateinit var adhkar: AdhkarView

    private fun openAdhkar() {
        if (Build.VERSION.SDK_INT >= 31) {
            val r = 14 * resources.displayMetrics.density
            view.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
        }
        adhkar.show(view.prayer, view.theme)
        recordEvent("adhkar opened")
    }

    private fun closeAdhkar() {
        adhkar.hide()
        if (Build.VERSION.SDK_INT >= 31) view.setRenderEffect(null)
    }

    private fun applyBrightness() {
        // Manual only: the slider sets the screen brightness directly (the phone's
        // auto-brightness is ignored while the app is open). Curved so the dim end
        // has fine control and the far right is full brightness.
        val v = view.brightness
        window.attributes = window.attributes.apply { screenBrightness = (0.002f + v * v * 0.998f) }
    }

    private fun newSession() {
        view.prayer = PrayerTimes.guess(lat, lng)
        tracker.expectedRakahs = view.prayer.rakahs
        tracker.reset()
        armed = false; flatSince = -1L
        matcher.learnRequested = true
        startRecording()
        if (videoOn) video.start(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + view.prayer.name, SystemClock.elapsedRealtime())
        view.recording = video.active
        Log.i(tag, "session start prayer=${view.prayer} lat=$lat lng=$lng")
        view.invalidate()
    }

    // ---------------- Touch: slider at the bottom, gestures elsewhere ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (tracker.done && e.y >= view.height * 0.2f) {
                    openAdhkar()                               // prayer finished → adhkar
                } else if (e.y < view.height * 0.2f) {
                    view.prayer = view.prayer.next()          // tap prayer name → next prayer
                    tracker.expectedRakahs = view.prayer.rakahs
                } else tracker.adjustRakah(+1)               // manual correction
                view.invalidate(); return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                view.debug = !view.debug
                applyBrightness(); view.invalidate(); return true
            }

            override fun onLongPress(e: MotionEvent) {
                buzz(longArrayOf(0, 40)); newSession()
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) < abs(vy) || abs(vx) < 800) return false
                val i = (THEMES.indexOf(view.theme) + if (vx < 0) 1 else THEMES.size - 1) % THEMES.size
                view.theme = THEMES[i]
                prefs.edit().putInt("theme", i).apply()
                return true
            }
        })
        view.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) view.sliderActive = ev.y > view.sliderTop
            if (view.sliderActive) {
                view.brightness = view.sliderValueAt(ev.x)
                applyBrightness()
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    view.sliderActive = false
                    prefs.edit().putFloat("brightness", view.brightness).apply()
                }
                view.invalidate(); true
            } else detector.onTouchEvent(ev)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (view.debug && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val d = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 0.05f else -0.05f
            tracker.nudgeBlock(d)
            view.invalidate(); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------- Camera ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()
                ).build()
            analysis.setAnalyzer(analysisExecutor) { analyze(it) }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (e: Exception) {
                Log.e(tag, "camera failed", e)
                view.status = "الكاميرا غير متاحة"; view.invalidate()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val y = proxy.planes[0]
        val grid = matcher.grid(y.buffer, proxy.width, proxy.height, y.rowStride, y.pixelStride)
        val sim = matcher.match(grid)
        val mean = grid.average().toFloat()
        val jpeg = video.grab(y.buffer, proxy.width, proxy.height, y.rowStride, y.pixelStride, SystemClock.elapsedRealtime())
        val sensorW = proxy.width
        val baseRot = proxy.imageInfo.rotationDegrees

        val rot = (proxy.imageInfo.rotationDegrees + rotOffset) % 360
        val frameW = if (rot % 180 == 0) proxy.width else proxy.height
        val media = proxy.image
        if (media == null) { proxy.close(); runOnUiThread { onSample(sim, 0f, mean) }; return }
        faceDetector.process(InputImage.fromMediaImage(media, rot))
            .addOnCompleteListener { task ->
                val f = if (task.isSuccessful)
                    (task.result.maxOfOrNull { it.boundingBox.width() } ?: 0) / frameW.toFloat() else 0f
                proxy.close()
                if (f > 0f) framesWithoutFace = 0
                else if (++framesWithoutFace >= 6) { framesWithoutFace = 0; rotOffset = (rotOffset + 90) % 360 }
                onSample(sim, f, mean)   // runs on the main thread
                if (jpeg != null) video.write(jpeg, SystemClock.elapsedRealtime(), rot, baseRot, sensorW,
                    if (task.isSuccessful) task.result else emptyList(), tracker)
            }
    }

    private fun onSample(sim: Float, face: Float, mean: Float) {
        val now = SystemClock.elapsedRealtime()
        tracker.process(now, sim, face)
        view.status = when {
            mean < 3f -> "مظلم جداً"            // too dark for the camera
            !matcher.hasReference -> "…"       // learning the empty view
            else -> ""
        }
        view.debugInfo = "light %.0f  rot %d  ref %s".format(mean, rotOffset, matcher.hasReference)
        if (now - lastLog > 250) {
            lastLog = now
            val line = "%d,%.3f,%.3f,%.0f,%s,%d,%s".format(
                now, sim, face, mean, tracker.state, tracker.sujoodCount, tracker.sittingNow)
            Log.d(tag, "S $line")
            recorder?.let { runCatching { it.write(line); it.newLine() } }
        }
        view.invalidate()
    }

    // ---------------- Recording (stays on the phone, for tuning) ----------------

    private fun startRecording() {
        runCatching { recorder?.close() }
        val dir = File(filesDir, "recordings").apply { mkdirs() }
        dir.listFiles()?.sortedBy { it.name }?.dropLast(14)?.forEach { it.delete() }
        val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        recorder = runCatching {
            File(dir, "$name-${view.prayer.name}.csv").bufferedWriter().apply {
                write("t,view,face,light,state,sujood,sitting"); newLine()
            }
        }.getOrNull()
    }

    private fun recordEvent(e: String) {
        Log.i(tag, "EVENT $e")
        recorder?.let { runCatching { it.write("# ${SystemClock.elapsedRealtime()} $e"); it.newLine(); it.flush() } }
        video.event(SystemClock.elapsedRealtime(), e)
    }

    // ---------------- Tracker events ----------------

    override fun onSujood(total: Int) {
        recordEvent("sujood total=$total rakah=${tracker.currentRakah} done=${tracker.done}")
        if (view.debug) buzz(longArrayOf(0, 30))
    }

    override fun onCalibrated(standFace: Float, fromFace: Boolean) {
        recordEvent("calibrated face=%.3f%s view=%.2f sujood<%.2f".format(standFace, if (fromFace) "" else "(default)", tracker.standView, tracker.blockedBelow))
        view.flashReady()          // one green pulse around the edges: calibrated, counting from now
    }

    override fun onUnexpectedSit() {
        recordEvent("unexpected-sit after rakah ${tracker.completedRakahs}")
        buzz(longArrayOf(0, 300, 200, 300))
    }

    // ---------------- Phone placed / picked up ----------------

    private lateinit var sensorManager: SensorManager
    private var armed = false
    private var flatSince = -1L
    private var movedSince = -1L
    private var learnedForThisPlacement = false

    override fun onResume() {
        super.onResume()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        recorder?.let { runCatching { it.flush() } }
        video.flush()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val mag = sqrt(x * x + y * y + z * z)
        val now = SystemClock.elapsedRealtime()
        val flat = z > 9.0f && abs(mag - 9.81f) < 0.8f
        tracker.phoneFlat = flat && flatSince >= 0 && now - flatSince > 800   // settled flat for a moment
        if (flat) {
            movedSince = -1
            if (flatSince < 0) flatSince = now
            // Phone just put down: learn what the empty view looks like from here.
            if (!learnedForThisPlacement && now - flatSince > 800) {
                learnedForThisPlacement = true
                matcher.learnRequested = true
                tracker.disarm()      // don't count you leaning over it; wait until you stand
                recordEvent("placed, learning view")
            }
            if (!armed && now - flatSince > 3000) armed = true
        } else {
            flatSince = -1
            val moved = z < 6.5f || abs(mag - 9.81f) > 2.5f
            if (moved) {
                learnedForThisPlacement = false
                if (tracker.armed) { tracker.disarm(); recordEvent("phone lifted, counting paused") }
                if (armed) {
                    if (movedSince < 0) movedSince = now
                    if (now - movedSince > 300) {
                        armed = false
                        if (tracker.sujoodCount > 0 && !tracker.done) {
                            recordEvent("picked-up-early ${tracker.completedRakahs}/${tracker.expectedRakahs}")
                            buzz(longArrayOf(0, 200, 120, 200, 120, 200))
                        }
                    }
                }
            } else movedSince = -1
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---------------- Location (GPS only, offline) ----------------

    @SuppressLint("MissingPermission")
    private fun updateLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }?.let { useLocation(it) }
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.PASSIVE_PROVIDER) -> LocationManager.PASSIVE_PROVIDER
            else -> return
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) { useLocation(l); lm.removeUpdates(this) }
            @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        runCatching { lm.requestLocationUpdates(provider, 0L, 0f, listener) }
    }

    private fun useLocation(l: Location) {
        val firstFix = !prefs.contains("lat")
        lat = l.latitude; lng = l.longitude
        prefs.edit().putFloat("lat", lat.toFloat()).putFloat("lng", lng.toFloat()).apply()
        if (firstFix && tracker.sujoodCount == 0) {
            view.prayer = PrayerTimes.guess(lat, lng); tracker.expectedRakahs = view.prayer.rakahs
            view.invalidate()
        }
    }

    // ---------------- Vibration ----------------

    @Suppress("DEPRECATION")
    private fun buzz(pattern: LongArray) {
        val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        else v.vibrate(pattern, -1)
    }

    /**
     * Test builds only: lets a connected computer drive the screen for demos, e.g.
     * adb shell am start -n com.rakah.counter/.MainActivity --es demo next
     * ("next" = +1 rak'ah, "reset" = new prayer, "adhkar" = open the adhkar).
     * Ignored completely in release builds.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        when (intent.getStringExtra("demo")) {
            "next" -> { tracker.adjustRakah(+1); view.invalidate() }
            "reset" -> newSession()
            "adhkar" -> openAdhkar()
            "tash" -> { tracker.expectedRakahs = 4; tracker.demoTashahhud(); view.invalidate() }
            "early" -> { tracker.expectedRakahs = 4; tracker.demoFirstSujoodOfRakah2(); view.invalidate() }
            "video_on" -> { prefs.edit().putBoolean("video", true).apply(); newSession() }
            "video_off" -> { prefs.edit().putBoolean("video", false).apply(); video.stop(); view.recording = false }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { recorder?.close() }
        video.stop()
        analysisExecutor.shutdown()
    }
}
