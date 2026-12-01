package com.rakah.counter

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.Sensor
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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Privacy: camera frames are analysed in memory and thrown away. Nothing is recorded or
 * saved, and the app has no internet permission.
 */
class MainActivity : ComponentActivity(), SujoodTracker.Listener, SensorEventListener {

    private val tag = "Rakah"
    private lateinit var view: CounterView
    private lateinit var prefs: SharedPreferences
    private val tracker = SujoodTracker()
    private val matcher = ViewMatcher()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private var lat = 41.01   // fallback: Istanbul, until GPS gives a fix
    private var lng = 28.98

    // Which way is "up" for faces? The phone can lie any way round, so the app finds the
    // rotation that shows your face upright and stays on it. It only occasionally peeks at
    // the other three (every 4th frame while no face is found), instead of spinning through
    // them, which used to make it miss your face most of the time.
    @Volatile private var bestOffset = 0
    private var probeIndex = 0
    private var frameNo = 0
    private var missStreak = 0

    // Small faces from the floor need the accurate detector; it's used only while calibrating
    // (a few seconds). During the prayer the fast one keeps up with your movements.
    private val accurateDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setMinFaceSize(0.04f).build())
    }
    private val fastDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f).build())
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
        deleteOldTestRecordings()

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

    /** Earlier test builds kept recordings for tuning; remove anything they left behind. */
    private fun deleteOldTestRecordings() {
        runCatching { File(filesDir, "video").deleteRecursively() }
        runCatching { File(filesDir, "recordings").deleteRecursively() }
    }

    private lateinit var adhkar: AdhkarView

    private fun openAdhkar() {
        if (Build.VERSION.SDK_INT >= 31) {
            val r = 14 * resources.displayMetrics.density
            view.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
        }
        adhkar.show(view.prayer, view.theme)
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
        if (tracker.manual) { tracker.manual = false; startCameraIfAllowed() }   // a new prayer starts automatic
        view.prayer = PrayerTimes.guess(lat, lng)
        tracker.expectedRakahs = view.prayer.rakahs
        tracker.reset()
        pickupArmed = false; flatSince = -1L
        matcher.learnRequested = true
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
                if (abs(vy) > abs(vx) && abs(vy) > 800) {        // up/down: manual ↔ automatic
                    if (vy > 0 && !tracker.manual) enterManual()
                    else if (vy < 0 && tracker.manual) exitManual()
                    return true
                }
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

    // ---------------- Manual mode ----------------

    /** Swipe down: stop the camera and count by tapping after each rak'ah (dark rooms, Fajr). */
    private fun enterManual() {
        tracker.manual = true
        cameraProvider?.unbindAll()                  // camera off: nothing is watching, saves battery
        view.enteredManual()
        buzz(longArrayOf(0, 30))
        view.invalidate()
    }

    /** Swipe up: back to automatic counting; calibrates again. */
    private fun exitManual() {
        tracker.manual = false
        tracker.disarm()
        matcher.learnRequested = true
        startCameraIfAllowed()
        buzz(longArrayOf(0, 30))
        view.invalidate()
    }

    private fun startCameraIfAllowed() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
    }

    // ---------------- Camera ----------------

    private var cameraProvider: ProcessCameraProvider? = null

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            if (tracker.manual) return@addListener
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

        // Mostly look at the rotation that worked; peek at another one now and then.
        frameNo++
        val probing = missStreak >= 4 && frameNo % 4 == 0
        val offset = if (probing) listOf(90, 180, 270).map { (bestOffset + it) % 360 }[probeIndex++ % 3] else bestOffset
        val rot = (proxy.imageInfo.rotationDegrees + offset) % 360
        val rw = if (rot % 180 == 0) proxy.width else proxy.height
        val rh = if (rot % 180 == 0) proxy.height else proxy.width
        val media = proxy.image
        if (media == null) { proxy.close(); runOnUiThread { onSample(sim, emptyList(), mean) }; return }
        val detector = if (tracker.armed) fastDetector else accurateDetector
        detector.process(InputImage.fromMediaImage(media, rot))
            .addOnCompleteListener { task ->
                val raw: List<Face> = if (task.isSuccessful) task.result else emptyList()
                proxy.close()
                val faces = raw.map { toObs(it, rw, rh, offset) }
                if (faces.isNotEmpty()) { missStreak = 0; if (probing) bestOffset = offset }
                else if (!probing) missStreak++
                onSample(sim, faces, mean)   // runs on the main thread
            }
    }

    /** Face size + center, turned back into the camera's fixed orientation. */
    private fun toObs(f: Face, rw: Int, rh: Int, offset: Int): FaceObs {
        val b = f.boundingBox
        val u = b.exactCenterX() / rw; val v = b.exactCenterY() / rh
        val (x, y) = when (offset) {
            90 -> v to 1 - u
            180 -> 1 - u to 1 - v
            270 -> 1 - v to u
            else -> u to v
        }
        return FaceObs(b.width() / rw.toFloat(), x, y)
    }

    private fun onSample(sim: Float, faces: List<FaceObs>, mean: Float) {
        tracker.process(SystemClock.elapsedRealtime(), sim, faces)
        view.tooDark = mean < 8f               // shown as "the light is too weak" while calibrating
        if (view.debug) view.debugInfo = "light %.0f  rot +%d  seen %d  you %.2f,%.2f".format(
            mean, bestOffset, tracker.calibSightings, tracker.userX, tracker.userY)
        view.invalidate()
    }

    // ---------------- Tracker events ----------------

    override fun onSujood(total: Int) {
        if (view.debug) buzz(longArrayOf(0, 30))
    }

    override fun onCalibrated(standFace: Float) {
        view.flashReady()          // one green pulse around the edges: calibrated, counting from now
    }

    override fun onUnexpectedSit() {
        buzz(longArrayOf(0, 300, 200, 300))
    }

    // ---------------- Phone placed / picked up ----------------

    private lateinit var sensorManager: SensorManager
    private var pickupArmed = false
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
                tracker.disarm()      // wait until you're seen standing, then calibrate
            }
            if (!pickupArmed && now - flatSince > 3000) pickupArmed = true
        } else {
            flatSince = -1
            val moved = z < 6.5f || abs(mag - 9.81f) > 2.5f
            if (moved) {
                learnedForThisPlacement = false
                if (tracker.armed) tracker.disarm()          // lifted: pause counting
                if (pickupArmed) {
                    if (movedSince < 0) movedSince = now
                    if (now - movedSince > 300) {
                        pickupArmed = false
                        if (tracker.sujoodCount > 0 && !tracker.done) buzz(longArrayOf(0, 200, 120, 200, 120, 200))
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

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }
}
