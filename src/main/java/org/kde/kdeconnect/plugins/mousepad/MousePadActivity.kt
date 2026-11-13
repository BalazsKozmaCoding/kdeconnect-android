/*
 * SPDX-FileCopyrightText: 2014 Ahmed I. Khalil <ahmedibrahimkhali@gmail.com>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.getSystemService
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.base.BaseActivity
import org.kde.kdeconnect.ui.PluginSettingsActivity
import org.kde.kdeconnect.ui.compose.components.addDeviceDisconnectedOverlay
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.ActivityMousepadBinding
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

class MousePadActivity :
    BaseActivity<ActivityMousepadBinding>(),
    GestureDetector.OnGestureListener,
    GestureDetector.OnDoubleTapListener,
    MousePadGestureDetector.OnGestureListener,
    SensorEventListener,
    SharedPreferences.OnSharedPreferenceChangeListener,
    OnApplyWindowInsetsListener {

    private lateinit var deviceId: String
    private lateinit var plugin: MousePadPlugin

    private var mPrevX: Float = 0f
    private var mPrevY: Float = 0f
    private var dragging: Boolean = false
    private var maybeDragging: Boolean = false
    private var accumulatedDragDistance2: Float = 0.0f
    private var mCurrentSensitivity: Float = 1.0f
    private var displayDpiMultiplier: Float = 1.0f
    private var scrollDirection: Int = 1
    private var scrollCoefficient: Double = 1.0
    private var allowGyro: Boolean = false
    private var gyroEnabled: Boolean = false
    // "Hold to use" mode: gyroscope input only moves the pointer while gyroHoldButton is held down.
    private var gyroHoldToUse: Boolean = false
    private var gyroHeld: Boolean = false

    // Pinch to zoom: a two-finger gesture is either a scroll or a pinch, decided by what changes first.
    private enum class TwoFingerMode { NONE, UNDECIDED, SCROLL, PINCH }
    private var pinchZoomEnabled: Boolean = false
    private var twoFingerMode = TwoFingerMode.NONE
    private var pinchStartSpan = 0f
    private var pinchStartFocusX = 0f
    private var pinchStartFocusY = 0f
    private var pinchLastStepSpan = 0f
    private var pinchHappened = false // suppresses the two-finger tap (right click) after a pinch
    private var touchSlop = 0f
    private var doubleTapDragEnabled: Boolean = false
    private var gyroscopeSensitivity: Int = 100
    private var isScrolling: Boolean = false
    private var accumulatedDistanceX: Double = 0.0
    private var accumulatedDistanceY: Double = 0.0
    private var pendingShowKeyboard: Boolean = false
    private var keyboardShown: Boolean = false

    private lateinit var mDetector: GestureDetector
    private var mSensorManager: SensorManager? = null
    private lateinit var mMousePadGestureDetector: MousePadGestureDetector
    private lateinit var mPointerAccelerationProfile: PointerAccelerationProfile

    private val mouseDelta = PointerAccelerationProfile.MouseDelta() // to be reused on every touch move event

    private lateinit var keyListenerView: KeyListenerView

    private lateinit var dictation: DictationController
    private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            dictation.startListening()
        } else {
            Toast.makeText(this, R.string.mousepad_dictation_no_permission, Toast.LENGTH_LONG).show()
        }
    }

    private var prefsApplied: Boolean = false

    override val binding: ActivityMousepadBinding by lazy {
        ActivityMousepadBinding.inflate(layoutInflater)
    }

    private enum class ClickType {
        LEFT,
        RIGHT,
        MIDDLE,
        NONE;

        companion object {
            fun fromString(s: String?): ClickType {
                return when (s) {
                    "left" -> LEFT
                    "right" -> RIGHT
                    "middle" -> MIDDLE
                    else -> NONE
                }
            }
        }
    }

    private var singleTapAction: ClickType = ClickType.NONE
    private var doubleTapAction: ClickType = ClickType.NONE
    private var tripleTapAction: ClickType = ClickType.NONE

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (gyroHoldToUse && !gyroHeld) {
            return
        }

        val values = event.values

        var x = -values[2] * 70 * (gyroscopeSensitivity / 100.0f)
        var y = -values[0] * 70 * (gyroscopeSensitivity / 100.0f)

        if (x < 0.25 && x > -0.25) {
            x = 0f
        } else {
            x *= (gyroscopeSensitivity / 100.0f)
        }

        if (y < 0.25 && y > -0.25) {
            y = 0f
        } else {
            y *= (gyroscopeSensitivity / 100.0f)
        }

        plugin.sendMouseDelta(x, y)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setSupportActionBar(binding.toolbarLayout.toolbar)
        requireNotNull(supportActionBar).setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)
        binding.mouseClickLeft.setOnClickListener { sendLeftClick() }
        binding.mouseClickMiddle.setOnClickListener { sendMiddleClick() }
        binding.mouseClickRight.setOnClickListener { sendRightClick() }
        setupGyroHoldButton()

        deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: ""
        val device = KdeConnect.getInstance().getDevice(deviceId)
        plugin = device?.getPlugin<MousePadPlugin>() ?: run {
            finish()
            return
        }
        binding.root.addDeviceDisconnectedOverlay(device)
        supportActionBar?.subtitle = device.name

        window.decorView.isHapticFeedbackEnabled = true

        mDetector = GestureDetector(this, this)
        mMousePadGestureDetector = MousePadGestureDetector(this)
        mDetector.setOnDoubleTapListener(this)
        mSensorManager = getSystemService<SensorManager>()
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()

        keyListenerView = binding.keyListener
        keyListenerView.setDeviceId(deviceId)
        ViewCompat.setOnApplyWindowInsetsListener(keyListenerView, this)

        plugin.preferences.registerOnSharedPreferenceChangeListener(this)

        setupControlsDrag()

        dictation = DictationController(
            context = this,
            binding = binding,
            prefs = plugin.preferences,
            hasMicPermission = { plugin.hasMicPermission() },
            requestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            sendText = { text ->
                val viaClipboard = plugin.preferences.getBoolean(getString(R.string.mousepad_dictation_via_clipboard), true)
                if (!viaClipboard || !plugin.sendTextViaClipboard(text)) {
                    plugin.sendText(text)
                }
            },
        )

        applyPrefs()

        // Technically xdpi and ydpi should be handled separately,
        // but since ydpi is usually almost equal to xdpi, only xdpi is used for the multiplier.
        displayDpiMultiplier = STANDARD_DPI / resources.displayMetrics.xdpi

        val decorView = window.decorView
        decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            if ((visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                var fullscreenType = 0

                fullscreenType = fullscreenType or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                fullscreenType = fullscreenType or View.SYSTEM_UI_FLAG_FULLSCREEN
                fullscreenType = fullscreenType or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

                window.decorView.systemUiVisibility = fullscreenType
            }
        }
    }

    override fun onResume() {
        applyPrefs()

        if (allowGyro && !gyroEnabled) {
            mSensorManager?.let {
                it.registerListener(this, it.getDefaultSensor(Sensor.TYPE_GYROSCOPE), SensorManager.SENSOR_DELAY_GAME)
            }
            gyroEnabled = true
        }

        invalidateOptionsMenu()

        super.onResume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pendingShowKeyboard) {
            showKeyboard()
            pendingShowKeyboard = false
        }
    }

    override fun onPause() {
        gyroHeld = false
        if (::dictation.isInitialized) {
            dictation.onPause()
        }
        if (gyroEnabled) {
            mSensorManager?.unregisterListener(this)
            gyroEnabled = false
        }
        super.onPause()
    }

    override fun onStop() {
        if (gyroEnabled) {
            mSensorManager?.unregisterListener(this)
            gyroEnabled = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::plugin.isInitialized) {
            plugin.preferences.unregisterOnSharedPreferenceChangeListener(this)
        }
        if (::dictation.isInitialized) {
            dictation.onDestroy()
        }
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!::plugin.isInitialized) {
            return false
        }

        menuInflater.inflate(R.menu.menu_mousepad, menu)

        val mouseButtonsEnabled = plugin.preferences.getBoolean(getString(R.string.mousepad_mouse_buttons_enabled_pref), true)

        menu.findItem(R.id.menu_right_click).isVisible = !mouseButtonsEnabled
        menu.findItem(R.id.menu_middle_click).isVisible = !mouseButtonsEnabled
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.menu_right_click -> {
                sendRightClick()
                true
            }
            R.id.menu_middle_click -> {
                sendMiddleClick()
                true
            }
            R.id.menu_open_mousepad_settings -> {
                val intent = PluginSettingsActivity.createIntent(this, deviceId, MousePadPlugin::class.java.simpleName)
                startActivity(intent)
                true
            }
            R.id.menu_show_keyboard -> {
                if (plugin.isKeyboardEnabled) {
                    toggleKeyboard()
                } else {
                    Toast.makeText(this, R.string.mousepad_keyboard_input_not_supported, Toast.LENGTH_SHORT).show()
                }
                true
            }
            R.id.menu_dictation -> {
                dictation.togglePanel()
                true
            }
            R.id.menu_open_compose_send -> {
                if (plugin.isKeyboardEnabled) {
                    showCompose()
                } else {
                    Toast.makeText(this, R.string.mousepad_keyboard_input_not_supported, Toast.LENGTH_SHORT).show()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pinchZoomEnabled) {
            trackPinch(event)
        }
        if (mMousePadGestureDetector.onTouchEvent(event)) {
            return true
        }
        if (mDetector.onTouchEvent(event)) {
            return true
        }

        val actionType = event.action

        if (isScrolling) {
            if (actionType == MotionEvent.ACTION_UP) {
                isScrolling = false
            } else {
                return false
            }
        }


        when (actionType) {
            MotionEvent.ACTION_DOWN -> {
                mPrevX = event.x
                mPrevY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val mCurrentX = event.x
                val mCurrentY = event.y

                val deltaX = (mCurrentX - mPrevX) * displayDpiMultiplier * mCurrentSensitivity
                val deltaY = (mCurrentY - mPrevY) * displayDpiMultiplier * mCurrentSensitivity

                if (maybeDragging) {
                    accumulatedDragDistance2 += deltaX * deltaX + deltaY * deltaY
                    if (accumulatedDragDistance2 >= MIN_DRAGGING_DISTANCE_SQUARED) {
                        maybeDragging = false
                        dragging = true
                        accumulatedDragDistance2 = 0.0f
                        plugin.sendSingleHold()
                    }
                } else {
                    // Run the mouse delta through the pointer acceleration profile
                    mPointerAccelerationProfile.touchMoved(deltaX, deltaY, event.eventTime)
                    mPointerAccelerationProfile.commitAcceleratedMouseDelta(mouseDelta)

                    plugin.sendMouseDelta(mouseDelta.x, mouseDelta.y)
                }

                mPrevX = mCurrentX
                mPrevY = mCurrentY
            }
            MotionEvent.ACTION_UP -> {
                if (doubleTapDragEnabled && maybeDragging) {
                    maybeDragging = false
                    accumulatedDragDistance2 = 0.0f
                    plugin.sendDoubleClick()
                }
            }
        }
        return true
    }

    override fun onDown(e: MotionEvent): Boolean = false

    override fun onShowPress(e: MotionEvent) {
        // From GestureDetector, left empty
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean = false

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_SCROLL) {
            val distanceY = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val distanceX = e.getAxisValue(MotionEvent.AXIS_HSCROLL)

            accumulatedDistanceX += distanceX
            accumulatedDistanceY += distanceY

            if (abs(accumulatedDistanceX) > MIN_DISTANCE_TO_SEND_SCROLL || abs(accumulatedDistanceY) > MIN_DISTANCE_TO_SEND_SCROLL) {
                sendScroll(accumulatedDistanceX, accumulatedDistanceY)
                accumulatedDistanceX = 0.0
                accumulatedDistanceY = 0.0
            }
        }

        return super.onGenericMotionEvent(e)
    }

    override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        // If only one thumb is used then cancel the scroll gesture
        if (e2.pointerCount <= 1) {
            return false
        }

        isScrolling = true

        // While a two-finger gesture may still turn out to be a pinch, or is one, don't scroll.
        if (pinchZoomEnabled && twoFingerMode != TwoFingerMode.SCROLL) {
            return true
        }

        var filteredDistanceX = distanceX
        var filteredDistanceY = distanceY

        val absX = abs(filteredDistanceX)
        val absY = abs(filteredDistanceY)

        // Suppress minor perpendicular motion near either axis while preserving
        // deliberate diagonal scrolling.
        if (absX < absY * DIRECTION_LOCK_RATIO) {
            filteredDistanceX = 0f
        } else if (absY < absX * DIRECTION_LOCK_RATIO) {
            filteredDistanceY = 0f
        }

        accumulatedDistanceX += filteredDistanceX * scrollCoefficient
        accumulatedDistanceY += filteredDistanceY * scrollCoefficient

        if (abs(accumulatedDistanceX) > MIN_DISTANCE_TO_SEND_SCROLL || abs(accumulatedDistanceY) > MIN_DISTANCE_TO_SEND_SCROLL) {
            sendScroll(-scrollDirection * accumulatedDistanceX, scrollDirection * accumulatedDistanceY)

            accumulatedDistanceX = 0.0
            accumulatedDistanceY = 0.0
        }

        return true
    }

    override fun onLongPress(e: MotionEvent) {
        if (!doubleTapDragEnabled && !dragging) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            plugin.sendSingleHold()
            dragging = true
        }
    }

    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean = false

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        when (singleTapAction) {
            ClickType.LEFT -> sendLeftClick()
            ClickType.RIGHT -> sendRightClick()
            ClickType.MIDDLE -> sendMiddleClick()
            ClickType.NONE -> {}
        }
        return true
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (!dragging) {
            if (doubleTapDragEnabled) {
                maybeDragging = true
            } else {
                plugin.sendDoubleClick()
            }
        }
        return true
    }

    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP && maybeDragging) {
            // Make sure we pass the event on to the general motion event handler which takes
            // care of ending an eventual drag.
            return false
        }
        return true
    }

    override fun onTripleFingerTap(ev: MotionEvent): Boolean {
        when (tripleTapAction) {
            ClickType.LEFT -> sendLeftClick()
            ClickType.RIGHT -> sendRightClick()
            ClickType.MIDDLE -> sendMiddleClick()
            ClickType.NONE -> {}
        }
        return true
    }

    override fun onDoubleFingerTap(ev: MotionEvent): Boolean {
        if (pinchHappened) {
            return true // a quick pinch is not a two-finger tap
        }
        when (doubleTapAction) {
            ClickType.LEFT -> sendLeftClick()
            ClickType.RIGHT -> sendRightClick()
            ClickType.MIDDLE -> sendMiddleClick()
            ClickType.NONE -> {}
        }
        return true
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        prefsApplied = false
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
        keyboardShown = imeInsets.bottom != 0 || imeInsets.top != 0 ||
            imeInsets.left != 0 || imeInsets.right != 0
        return ViewCompat.onApplyWindowInsets(v, insets)
    }

    private fun sendLeftClick() {
        if (dragging) {
            plugin.sendSingleRelease()
            dragging = false
        } else {
            plugin.sendLeftClick()
        }
    }

    private fun sendMiddleClick() {
        plugin.sendMiddleClick()
    }

    private fun sendRightClick() {
        plugin.sendRightClick()
    }

    private fun sendScroll(x: Double, y: Double) {
        plugin.sendScroll(x, y)
    }

    private fun toggleKeyboard() {
        if (keyboardShown) {
            hideKeyboard()
        } else {
            showKeyboard()
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService<InputMethodManager>()
        if (::keyListenerView.isInitialized) {
            imm?.hideSoftInputFromWindow(keyListenerView.windowToken, 0)
        }
    }

    private fun showKeyboard() {
        val imm = getSystemService<InputMethodManager>()
        if (::keyListenerView.isInitialized) {
            keyListenerView.requestFocus()
            imm?.showSoftInput(keyListenerView, 0)
        }
    }

    private fun showCompose() {
        val intent = Intent(this, ComposeSendActivity::class.java)
        intent.putExtra(ComposeSendActivity.EXTRA_DEVICE_ID, deviceId)
        startActivity(intent)
    }

    private fun applyPrefs() {
        if (prefsApplied) return

        val p = plugin.preferences

        val reverseScroll = p.getBoolean(getString(R.string.mousepad_scroll_direction), false)
        scrollDirection = if (reverseScroll) -1 else 1

        var scrollSensitivity = p.getInt(getString(R.string.mousepad_scroll_sensitivity), 100)
        if (scrollSensitivity == 0) scrollSensitivity = 1
        scrollCoefficient = (scrollSensitivity / 100f).toDouble().pow(1.5)

        if (::dictation.isInitialized) {
            dictation.applyPrefs()
        }

        allowGyro = isGyroSensorAvailable() && p.getBoolean(getString(R.string.gyro_mouse_enabled), false)
        if (allowGyro) {
            gyroscopeSensitivity = p.getInt(getString(R.string.gyro_mouse_sensitivity), 100)
        }
        gyroHoldToUse = allowGyro && p.getBoolean(getString(R.string.gyro_mouse_hold_to_use), false)
        if (!gyroHoldToUse) {
            gyroHeld = false
        }
        binding.gyroHoldButton.visibility = if (gyroHoldToUse) View.VISIBLE else View.GONE

        pinchZoomEnabled = p.getBoolean(getString(R.string.mousepad_pinch_zoom), false)

        val singleTapSetting = p.getString(
            getString(R.string.mousepad_single_tap_key),
            getString(R.string.mousepad_default_single),
        )
        val doubleTapSetting = p.getString(
            getString(R.string.mousepad_double_tap_key),
            getString(R.string.mousepad_default_double),
        )
        val tripleTapSetting = p.getString(
            getString(R.string.mousepad_triple_tap_key),
            getString(R.string.mousepad_default_triple),
        )
        val sensitivitySetting = p.getString(
            getString(R.string.mousepad_sensitivity_key),
            getString(R.string.mousepad_default_sensitivity),
        )

        val accelerationProfileName = p.getString(
            getString(R.string.mousepad_acceleration_profile_key),
            getString(R.string.mousepad_default_acceleration_profile),
        ) ?: getString(R.string.mousepad_default_acceleration_profile)

        mPointerAccelerationProfile = PointerAccelerationProfileFactory.getProfileWithName(accelerationProfileName)

        singleTapAction = ClickType.fromString(singleTapSetting)
        doubleTapAction = ClickType.fromString(doubleTapSetting)
        tripleTapAction = ClickType.fromString(tripleTapSetting)

        when (sensitivitySetting) {
            "slowest" -> mCurrentSensitivity = 0.2f
            "aboveSlowest" -> mCurrentSensitivity = 0.5f
            "default" -> mCurrentSensitivity = 1.0f
            "aboveDefault" -> mCurrentSensitivity = 1.5f
            "fastest" -> mCurrentSensitivity = 2.0f
            else -> {
                mCurrentSensitivity = 1.0f
                return
            }
        }
        if (p.getBoolean("pref_mousepad_show_keyboard", true)) {
            if (hasWindowFocus()) {
                showKeyboard()
            } else {
                // Defer until the window gains focus, see pendingShowKeyboard.
                pendingShowKeyboard = true
            }
        } else {
            hideKeyboard()
        }

        if (p.getBoolean(getString(R.string.mousepad_mouse_buttons_enabled_pref), true)) {
            binding.mouseButtons.visibility = View.VISIBLE
        } else {
            binding.mouseButtons.visibility = View.GONE
        }
        // The drag handle only makes sense when there is something to move.
        binding.controlsDragHandle.visibility =
            if (binding.mouseButtons.visibility == View.VISIBLE || binding.gyroHoldButton.visibility == View.VISIBLE) View.VISIBLE else View.GONE

        doubleTapDragEnabled = p.getBoolean(getString(R.string.mousepad_doubletap_drag_enabled_pref), true)
        binding.mousepadInfo.setText(
            if (doubleTapDragEnabled) R.string.mousepad_info_double_tap
            else R.string.mousepad_info
        )

        prefsApplied = true
    }

    /**
     * Pinch to zoom. When exactly two fingers are down, decide whether the gesture is a scroll (the
     * fingers move together) or a pinch (the distance between them changes), whichever shows first.
     * During a pinch, every PINCH_ZOOM_STEP change of the finger distance sends one zoom step.
     */
    private fun trackPinch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                twoFingerMode = TwoFingerMode.NONE
                pinchHappened = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    twoFingerMode = TwoFingerMode.UNDECIDED
                    pinchStartSpan = span(event)
                    pinchLastStepSpan = pinchStartSpan
                    pinchStartFocusX = (event.getX(0) + event.getX(1)) / 2
                    pinchStartFocusY = (event.getY(0) + event.getY(1)) / 2
                } else {
                    twoFingerMode = TwoFingerMode.NONE // three or more fingers: not a pinch
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount != 2) return
                val span = span(event)
                when (twoFingerMode) {
                    TwoFingerMode.UNDECIDED -> {
                        val spanChange = abs(span - pinchStartSpan)
                        val focusMove = hypot(
                            (event.getX(0) + event.getX(1)) / 2 - pinchStartFocusX,
                            (event.getY(0) + event.getY(1)) / 2 - pinchStartFocusY,
                        )
                        if (spanChange > 2 * touchSlop && spanChange > PINCH_DOMINANCE * focusMove) {
                            twoFingerMode = TwoFingerMode.PINCH
                            pinchHappened = true
                        } else if ((focusMove > 1.5f * touchSlop && spanChange < focusMove) || focusMove > 4 * touchSlop) {
                            // Mostly a translation (in a one-finger-still pinch the focus moves only half
                            // as fast as the span changes, so that is caught as a pinch above first).
                            twoFingerMode = TwoFingerMode.SCROLL
                        }
                    }
                    TwoFingerMode.PINCH -> {
                        if (pinchLastStepSpan > 0f) {
                            val ratio = span / pinchLastStepSpan
                            if (ratio >= PINCH_ZOOM_STEP) {
                                plugin.sendZoom(zoomIn = true)
                                pinchLastStepSpan = span
                            } else if (ratio <= 1 / PINCH_ZOOM_STEP) {
                                plugin.sendZoom(zoomIn = false)
                                pinchLastStepSpan = span
                            }
                        }
                    }
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // The gesture ends when a finger lifts; the remaining finger does not restart it.
                if (twoFingerMode != TwoFingerMode.NONE) {
                    twoFingerMode = TwoFingerMode.NONE
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoFingerMode = TwoFingerMode.NONE
        }
    }

    private fun span(event: MotionEvent): Float =
        hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))

    /**
     * The block with the gyroscope button and the mouse buttons can be dragged up or down by its
     * handle, so it sits where the thumb reaches it. The position is saved as a bottom margin in dp.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupControlsDrag() {
        val controls = binding.bottomControls
        val density = resources.displayMetrics.density
        val savedDp = plugin.preferences.getInt(getString(R.string.mousepad_controls_offset), 0)
        (controls.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (savedDp * density).toInt()

        var startRawY = 0f
        var startMargin = 0
        binding.controlsDragHandle.setOnTouchListener { _, event ->
            val lp = controls.layoutParams as ViewGroup.MarginLayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawY = event.rawY
                    startMargin = lp.bottomMargin
                    window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                MotionEvent.ACTION_MOVE -> {
                    val parent = controls.parent as View
                    // Keep at least the toolbar-sized area above the block free.
                    val maxMargin = (parent.height - controls.height - (CONTROLS_MIN_TOP_SPACE_DP * density)).toInt().coerceAtLeast(0)
                    lp.bottomMargin = (startMargin + (startRawY - event.rawY)).toInt().coerceIn(0, maxMargin)
                    controls.layoutParams = lp
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    plugin.preferences.edit()
                        .putInt(getString(R.string.mousepad_controls_offset), (lp.bottomMargin / density).toInt())
                        .apply()
                }
            }
            true
        }
    }

    /**
     * In "hold to use" mode the gyroscope moves the pointer only while this button is held down;
     * a quick tap on it is a left click.
     * The listener returns false, so the button still handles the touch itself (pressed look, ripple)
     * and the touch never reaches the touchpad handling in onTouchEvent.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupGyroHoldButton() {
        binding.gyroHoldButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gyroHeld = true
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                MotionEvent.ACTION_UP -> {
                    gyroHeld = false
                    // A quick tap (not a hold) is a left click.
                    if (event.eventTime - event.downTime < GYRO_BUTTON_TAP_MS) {
                        sendLeftClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> gyroHeld = false
            }
            false
        }
    }

    private fun isGyroSensorAvailable(): Boolean {
        return mSensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    }

    override fun onSupportNavigateUp(): Boolean {
        hideKeyboard()
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"

        private const val MIN_DISTANCE_TO_SEND_SCROLL = 2.5f // touch gesture scroll
        private const val DIRECTION_LOCK_RATIO = 0.5f
        private const val PINCH_ZOOM_STEP = 1.25f // finger distance ratio for one zoom step
        private const val PINCH_DOMINANCE = 1.5f // span change must beat focus movement by this much
        private const val GYRO_BUTTON_TAP_MS = 200L // shorter press on the gyroscope button = left click
        private const val CONTROLS_MIN_TOP_SPACE_DP = 96 // free touchpad area kept above the movable buttons
        private const val STANDARD_DPI = 240.0f // = hdpi
        private const val MIN_DRAGGING_DISTANCE_SQUARED = 25.0f // distance squared to move after a double tap to start dragging
    }
}
