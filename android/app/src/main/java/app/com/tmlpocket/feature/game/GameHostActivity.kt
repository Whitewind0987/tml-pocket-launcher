package app.com.tmlpocket.feature.game

import app.com.tmlpocket.core.localization.LauncherStrings
import app.com.tmlpocket.feature.settings.launcherThemeStyle
import android.app.Activity
import android.content.BroadcastReceiver
import android.hardware.input.InputManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.Process
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.com.tmlpocket.R
import app.com.tmlpocket.core.platform.AndroidBridge
import app.com.tmlpocket.core.platform.NativeCoreClr
import app.com.tmlpocket.core.platform.loadNativeLibrary
import app.com.tmlpocket.core.runtime.GameRuntime
import app.com.tmlpocket.core.ui.launcherColors
import androidx.compose.ui.graphics.toArgb
import app.com.tmlpocket.feature.launcher.LoadingArtwork
import app.com.tmlpocket.feature.launcher.LoadingMusicPlayer
import app.com.tmlpocket.feature.settings.LauncherSettings
import app.com.tmlpocket.feature.settings.hideSystemMousePointer
import app.com.tmlpocket.feature.renderers.Fna3dVersion
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt
import org.libsdl.app.SDL
import android.view.SurfaceView

/** Owns the SDL process; installation and downloads stay in the launcher Activity. */
abstract class GameHostActivity : Activity(), InputManager.InputDeviceListener {
    private external fun nativeSetHardwareKeyboard(active: Boolean)
    private external fun nativeSurfaceMouse(x: Float, y: Float, buttons: Int)
    private val inputDevices = GameInputDevices(::nativeSetHardwareKeyboard) {
        nativeSurfaceMouse(0f, 0f, MOUSE_DISCONNECTED)
    }
    private var ignoringEdgeTouch = false
    private var edgeTouchDownX = 0f
    private var edgeTouchDownY = 0f

    override fun onInputDeviceAdded(id: Int) = Unit
    override fun onInputDeviceRemoved(id: Int) = inputDevices.remove(id)
    override fun onInputDeviceChanged(id: Int) {
        if (InputDevice.getDevice(id) == null) inputDevices.remove(id)
    }

    private fun isSystemEdgeGestureStart(event: MotionEvent): Boolean {
        val edgeSlopPx = 16f * resources.displayMetrics.density
        val width = window?.decorView?.width?.toFloat()?.takeIf { it > 0f } ?: resources.displayMetrics.widthPixels.toFloat()
        val height = window?.decorView?.height?.toFloat()?.takeIf { it > 0f } ?: resources.displayMetrics.heightPixels.toFloat()
        val x = event.rawX.takeIf { it > 0f || event.x == 0f } ?: event.x
        val y = event.rawY.takeIf { it > 0f || event.y == 0f } ?: event.y
        return y < edgeSlopPx || y > height - edgeSlopPx || x < edgeSlopPx || x > width - edgeSlopPx
    }

    // Only the finger branch of SDLSurface can request the touch UI. Hover, wheel,
    // pen and overlay events never reach this handoff.
    fun recordSurfaceTouch(event: MotionEvent) {
        if (!bridgeAttached || !activityResumed || !hasWindowFocus()) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ignoringEdgeTouch = inputDevices.active && isSystemEdgeGestureStart(event)
                if (ignoringEdgeTouch) {
                    edgeTouchDownX = event.rawX
                    edgeTouchDownY = event.rawY
                } else inputDevices.reset()
            }
            MotionEvent.ACTION_UP -> {
                if (ignoringEdgeTouch && shouldClearHardwareOnEdgeTapUp(
                        edgeTouchDownX, edgeTouchDownY, event.rawX, event.rawY, 20f * resources.displayMetrics.density,
                    )) inputDevices.reset()
                ignoringEdgeTouch = false
            }
            MotionEvent.ACTION_CANCEL -> ignoringEdgeTouch = false
        }
    }

    private fun resetInputDevices() {
        ignoringEdgeTouch = false
        inputDevices.reset()
    }

    fun recordSurfaceMouse(view: View, event: MotionEvent, index: Int, relative: Boolean) {
        if (!bridgeAttached || !activityResumed || !hasWindowFocus() || view.width <= 0 || view.height <= 0) return
        inputDevices.mouse(event.deviceId)
        if (relative) {
            nativeSurfaceMouse(0f, 0f, MOUSE_RELATIVE)
            return
        }
        val buttons = when (event.actionMasked) {
            MotionEvent.ACTION_CANCEL -> 0
            MotionEvent.ACTION_DOWN -> event.buttonState.takeIf { it != 0 } ?: MotionEvent.BUTTON_PRIMARY
            MotionEvent.ACTION_BUTTON_PRESS -> if (Build.VERSION.SDK_INT >= 23) event.buttonState or event.actionButton else event.buttonState
            MotionEvent.ACTION_BUTTON_RELEASE -> if (Build.VERSION.SDK_INT >= 23) event.buttonState and event.actionButton.inv() else event.buttonState
            else -> event.buttonState
        }
        val x = (event.getX(index) / (view.width - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        val y = (event.getY(index) / (view.height - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        nativeSurfaceMouse(x, y, buttons)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // Hover and wheel events bypass dispatchTouchEvent. Send physical mouse
        // motion to SDL directly while Android overlays are not interactive.
        if (!startupVisible && !failed && overlay?.interactive != true && event.pointerCount > 0 &&
            org.libsdl.app.SDLSurface.isMousePointer(event, 0)) {
            sdlSurface()?.let { return it.dispatchGenericMotionEvent(event) }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    protected abstract fun sdlSurface(): SurfaceView?
    protected abstract fun sdlLoadFailed(): Boolean
    protected abstract fun sdlEditorFocused(): Boolean
    protected abstract fun sdlKeyboardShown(): Boolean
    protected abstract fun clearSdlKeyboardShown()
    protected abstract fun hideSdlIme()
    protected abstract fun showSdlIme(): Boolean
    protected abstract fun sdlHasFocus(): Boolean
    @Volatile private var modLoading = false
    protected fun isModLoading() = modLoading && !failed && !userRequestedExit
    protected abstract fun finishBackgroundLoad()

    fun setModLoading(loading: Boolean) {
        modLoading = loading
        if (!loading) runOnUiThread { if (!modLoading && !isDestroyed) finishBackgroundLoad() }
    }
    protected abstract fun clearSdlFocus()
    protected abstract fun isSdlJoystick(device: Int): Boolean
    protected open fun sdlOnCreate(savedInstanceState: Bundle?) = super.onCreate(savedInstanceState)
    protected open fun sdlOnPause() = super.onPause()
    protected open fun sdlOnResume() = super.onResume()
    protected open fun sdlOnStop() = super.onStop()
    protected open fun sdlOnStart() = super.onStart()
    protected open fun sdlOnWindowFocusChanged(hasFocus: Boolean) = super.onWindowFocusChanged(hasFocus)
    protected open fun sdlOnDestroy() = super.onDestroy()
    protected open fun sdlDispatchKeyEvent(event: KeyEvent) = super.dispatchKeyEvent(event)

    // SDL is a platform Activity. Its error callback can create Compose content inside super.onCreate.
    private val viewOwners = object : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
    }

    internal val inlineName = InlineControlName(this)
    internal fun openControlName(id: Int, options: org.json.JSONObject) {
        if (!isFinishing && !isDestroyed) inlineName.open(id, options, sdlSurface() ?: return)
    }
    private var overlay: GameOverlay? = null
    private var modReloadOverlay: ModReloadOverlay? = null
    private var bootMusicPlayer: LoadingMusicPlayer? = null
    private var toolsOverlay: GameToolsOverlay? = null
    private var startupView: View? = null
    private var startupStatusText: TextView? = null
    private var startupProgressBar: ProgressBar? = null
    private var startupPercentText: TextView? = null
    private var startupLastPercent = 26
    private var startupStringsContext: Context? = null
    private var noticeBanner: GameNoticeView? = null
    private val hideNoticeBanner = Runnable { noticeBanner?.visibility = View.GONE }
    private val startupHistory = ArrayDeque<String>()
    private var failureDismissed: CountDownLatch? = null
    private val startupStatusLock = Any()
    @Volatile private var latestDetail = ""
    @Volatile private var startupVisible = true
    @Volatile private var rendererFirstFrame = false
    @Volatile private var bootModLoadActive = false
    @Volatile private var modLoadSessionActive = false
    @Volatile private var modLoadCancelSent = false
    @Volatile private var modLoadLastStage = -1
    @Volatile private var lastModLoadError = false
    @Volatile private var coldBootRevealing = false
    private var crashSession: String? = null
    @Volatile private var failed = false
    @Volatile private var userRequestedExit = false
    private var hideSystemPointer = true
    fun hideSystemMousePointer(): Boolean = hideSystemPointer

    @Volatile private var keepAspectRatio = false
    @Volatile private var decoupledWorldScaleActive = false
    @Volatile private var surfaceAspectWidth = 0
    @Volatile private var surfaceAspectHeight = 0
    private var bridgeAttached = false
    private var documentSelection: CompletableFuture<Intent?>? = null
    private var activityResumed = false
    internal val gameToolsPreferences by lazy { getSharedPreferences("game-tools", Context.MODE_PRIVATE) }

    // UI-thread state. A managed Disable can be an acknowledgement of a user dismissal.
    private enum class GameIme { IDLE, REQUESTED, MANUAL, DISMISSED }
    private var gameIme = GameIme.IDLE
    private val gameImeRequested get() = gameIme == GameIme.REQUESTED || gameIme == GameIme.MANUAL
    private var lastGameImeVisible: Boolean? = null
    private var lastImeCoverage = 0f
    private var highRefreshRateEnabled: Boolean? = null
    private var cachedGameFrameRateCap: Int? = null
    private val editorRejoin = object : BroadcastReceiver() {
        override fun onReceive(context: Context, request: Intent) {
            if (isFinishing || failed || !bridgeAttached) return
            val packId = request.getStringExtra("packId")
            if (request.getStringExtra("instance") != intent.getStringExtra("instance") ||
                (packId != null && packId != intent.getStringExtra("packId"))) {
                setResult(Activity.RESULT_FIRST_USER, LauncherSettings(context).localizedContext().getString(R.string.game_exit_to_switch_layout), null)
                return
            }
            // Give the foreground launcher the existing, validated game intent to reorder.
            val game = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra("layoutEditor", request.getIntExtra("layoutEditor", 0))
            setResult(Activity.RESULT_OK, null, Bundle().apply { putParcelable("game", game); putInt("task", taskId) })
        }
    }
    fun getMainThreadStackSize(): Long = GameRuntime.THREAD_STACK_BYTES
    @Suppress("DEPRECATION")
    private val launchProgress by lazy { intent.getParcelableExtra<ResultReceiver>("launchProgress") }

    private val fna3d by lazy {
        Fna3dVersion.find(intent.getStringExtra("fna3dVersion")) ?: Fna3dVersion.CURRENT
    }

    fun getLibraries() = arrayOf("SDL3", "SDL2_compat", "FAudio_sdl3", fna3d.library, "theorafile", "main")

    override fun onCreate(savedInstanceState: Bundle?) {
        crashSession = intent.getStringExtra("crashSession")
        crashSession?.let { session ->
            runCatching { GameCrashReports.started(this, session) }
                .onFailure { Log.e(TAG, "Could not initialize game crash journal", it) }
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
                if (!userRequestedExit) GameCrashReports.failed(this, session, failure)
                if (previous != null) previous.uncaughtException(thread, failure)
                else Process.killProcess(Process.myPid())
            }
        }
        viewOwners.controller.performAttach()
        viewOwners.controller.performRestore(savedInstanceState)
        window.decorView.setViewTreeLifecycleOwner(viewOwners)
        window.decorView.setViewTreeSavedStateRegistryOwner(viewOwners)
        sdlOnCreate(savedInstanceState)
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ::handleGameBack,
            )
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        enterImmersiveMode()
        if (sdlLoadFailed()) return
        // Present a focusable window before Android waits for the first SDL buffer.
        val gameSurface = checkNotNull(sdlSurface())
        gameSurface.visibility = View.INVISIBLE
        gameSurface.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGameWindowVisibility() }
        val launcherSettings = LauncherSettings(this)
        val preferences = launcherSettings.read()
        hideSystemPointer = intent.getBooleanExtra(EXTRA_HIDE_SYSTEM_MOUSE_POINTER, preferences.hideSystemMousePointer)
        if (hideSystemPointer) {
            // The window also resolves the pointer over overlays and outside the SDL surface.
            window.decorView.pointerIcon = PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)
        }
        keepAspectRatio = preferences.optBoolean("keepAspectRatio", false)
        decoupledWorldScaleActive = preferences.optBoolean("decoupledWorldScale", false)
        GameSurfacePolicy.resolveAspectTarget(preferences)?.let { (w, h) ->
            surfaceAspectWidth = w
            surfaceAspectHeight = h
        }
        (gameSurface.parent as? View)?.let { container ->
            container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                if (keepAspectRatio && !decoupledWorldScaleActive && surfaceAspectWidth > 0 &&
                    (newW != oldRight - oldLeft || newH != oldBottom - oldTop)
                ) {
                    container.post { applySurfaceAspectLayout(newW, newH) }
                }
            }
        }
        applySurfaceAspectLayout()
        val strings = launcherSettings.localizedContext(preferences)
        startupStringsContext = strings
        val loadingAnimationEnabled = preferences.optBoolean("loadingAnimationEnabled", true)
        val wantHighRefresh = preferences.optBoolean("highRefreshRate", true).also {
            highRefreshRateEnabled = it
        }
        if (wantHighRefresh) {
            gameSurface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) = requestHighRefresh()
                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = requestHighRefresh()
                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
            })
            requestHighRefresh()
        }
        // Existing installations can still have the two retired switches.
        gameToolsPreferences.edit().remove("autoShowKeyboard").remove("hideFpsInInventory").apply()
        toolsOverlay = GameToolsOverlay(this).also { addContentView(it, ViewGroup.LayoutParams(-1, -1)) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val density = resources.displayMetrics.density
            val padH = (24 * density).roundToInt()
            val artWidth = (180 * density).roundToInt()
            val artHeight = (158 * density).roundToInt()
            val barWidth = (300 * density).roundToInt()
            val skin = preferences.launcherThemeStyle
            val dark = when (preferences.optString("theme")) {
                "light" -> false
                "dark", "tml" -> true
                else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
            val colors = if (skin == "liquid") null else launcherColors(skin, dark)
            val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = startupLastPercent
                progressTintList = android.content.res.ColorStateList.valueOf(colors?.primary?.toArgb() ?: 0xFFFF8EC7.toInt())
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colors?.surfaceVariant?.toArgb() ?: 0xFF232A42.toInt())
            }
            val percentLabel = TextView(this).apply {
                text = "$startupLastPercent%"
                setTextColor(colors?.primary?.toArgb() ?: 0xFFFFCBE5.toInt())
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(padH, (6 * density).roundToInt(), padH, 0)
            }
            val label = TextView(this).apply {
                setTextColor(colors?.onSurfaceVariant?.toArgb() ?: 0xFFA6B2D1.toInt())
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(padH, (4 * density).roundToInt(), padH, 0)
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(if (colors != null && !dark) colors.background.copy(alpha = .78f).toArgb() else 0x38000000)
                addView(
                    if (loadingAnimationEnabled) {
                        LoadingArtwork.view(this@GameHostActivity, skin, preferences.optBoolean("motion", true), cropFill = true)
                    } else {
                        View(this@GameHostActivity)
                    },
                    LinearLayout.LayoutParams(artWidth, artHeight),
                )
                addView(progressBar, LinearLayout.LayoutParams(barWidth, (10 * density).roundToInt()).apply {
                    topMargin = (20 * density).roundToInt()
                })
                addView(percentLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            startupProgressBar = progressBar
            startupPercentText = percentLabel
            startupStatusText = label
            val bootMusicVol = preferences.optInt("loadingMusicVolume", 75).coerceIn(0, 100) / 100f
            val bgVideoAudio = preferences.optBoolean("loadingBackgroundVideoAudio", false) &&
                LoadingArtwork.isCustomVideo(this, background = true)
            val loadingScreen = FrameLayout(this).apply {
                addView(LoadingArtwork.view(
                    this@GameHostActivity,
                    skin,
                    preferences.optBoolean("motion", true),
                    background = true,
                    playAudio = bgVideoAudio,
                    volume = bootMusicVol,
                ))
                addView(container)
            }
            startupView = loadingScreen
            addContentView(
                loadingScreen,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            if (!bgVideoAudio && bootMusicVol > 0.001f) {
                bootMusicPlayer = LoadingMusicPlayer(this, bootMusicVol, intent.getIntExtra("musicStartMs", 0))
            }
        } else {
            val bootMusicVol = preferences.optInt("loadingMusicVolume", 75).coerceIn(0, 100) / 100f
            val bgVideoAudio = preferences.optBoolean("loadingBackgroundVideoAudio", false) &&
                LoadingArtwork.isCustomVideo(this, background = true)
            ensureModReloadOverlay().startColdBoot(
                detail = strings.getString(R.string.launch_prepare),
                percent = startupLastPercent,
                bgVideoAudio = bgVideoAudio,
                bgVideoVol = bootMusicVol,
            )
            if (!bgVideoAudio && bootMusicVol > 0.001f) {
                bootMusicPlayer = LoadingMusicPlayer(this, bootMusicVol, intent.getIntExtra("musicStartMs", 0))
            }
        }
        val preparing = strings.getString(R.string.launch_prepare)
        latestDetail = preparing
        crashSession?.let { GameCrashReports.stage(this, it, preparing) }
        updateStartupStatus(preparing, 26)
        AndroidBridge.attach(this)
        bridgeAttached = true
        AndroidBridge.setAdpfEnabled(preferences.optBoolean("adpfEnabled", true))
        getSystemService(InputManager::class.java).registerInputDeviceListener(this, null)
        AndroidBridge.setStartupLoading(true)
        DiscordPresence.start(this, intent.getStringExtra("tmlVersion"))
        val filter = IntentFilter(EDITOR_REJOIN)
        if (Build.VERSION.SDK_INT >= 33)
            registerReceiver(editorRejoin, filter, Context.RECEIVER_NOT_EXPORTED)
        else
            registerReceiver(editorRejoin, filter, "$packageName.permission.GAME_SESSION", null)
        queueEditor(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.setOnApplyWindowInsetsListener { view, insets ->
                val bottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                observeGameIme(insets.isVisible(WindowInsets.Type.ime()), keyboardTop = view.rootView.height - bottom)
                overlay?.updateKeyboardInset(bottom)
                view.onApplyWindowInsets(insets)
            }
            window.decorView.requestApplyInsets()
        } else {
            val frame = Rect()
            window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
                val current = overlay
                window.decorView.getWindowVisibleDisplayFrame(frame)
                val bottom = (window.decorView.rootView.height - frame.bottom).coerceAtLeast(0)
                if (current?.showingTextPrompt == true) current.updateKeyboardInset(bottom)
                // Older Android reports the keyboard through the visible window frame.
                val visible = bottom > 100 * resources.displayMetrics.density
                if (gameImeRequested || lastGameImeVisible == true) observeGameIme(visible, keyboardTop = frame.bottom)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (bridgeAttached) queueEditor(intent)
    }

    private fun queueEditor(source: Intent) {
        val editor = source.getIntExtra("layoutEditor", 0)
        if (editor != 0) NativeCoreClr.nativeRequestControlEditor(editor, true)
    }

    fun loadLibraries() {
        for (library in getLibraries()) {
            crashSession?.let { GameCrashReports.stage(this, it, "Loading native component: $library") }
            try {
                Log.i(TAG, "Loading game library $library")
                loadNativeLibrary(library) { SDL.loadLibrary(it, this) }
            } catch (failure: Throwable) {
                failed = true
                crashSession?.let { GameCrashReports.failed(this, it, failure) }
                throw failure
            }
        }
    }

    // Keep the game locked to landscape while allowing 180-degree landscape sensor flips.
    override fun setRequestedOrientation(requestedOrientation: Int) {
        super.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
    }



    // Suppress the on-screen soft IME when a physical hardware keyboard is active so keys/shortcuts stay on SDLSurface.
    private fun hasActiveHardwareKeyboard(): Boolean =
        resources.configuration.keyboard == Configuration.KEYBOARD_QWERTY &&
            resources.configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    private fun canUseGameIme(manual: Boolean = gameIme == GameIme.MANUAL): Boolean =
        activityResumed && !startupVisible && !failed && overlay?.interactive != true &&
            !inlineName.active && (manual || !hasActiveHardwareKeyboard())

    // SDL enables text events during window creation, before a game text field is focused.
    fun shouldShowTextInput(): Boolean = gameImeRequested && canUseGameIme()

    fun shouldHideTextInput(): Boolean =
        overlay?.interactive != true && !inlineName.active && sdlEditorFocused() &&
            !gameImeRequested

    // Floating keyboards and IME toolbars/popups can steal window focus while the activity stays resumed.
    fun shouldKeepFocusForTextInput(): Boolean =
        activityResumed && !startupVisible && !failed && overlay?.interactive != true &&
            (inlineName.active || sdlKeyboardShown() || shouldShowTextInput())

    internal fun requestGameIme(request: Int) {
        if (request == 0) {
            if (gameImeRequested) {
                gameIme = GameIme.IDLE
                Log.i(IME_TAG, "Game IME close requested")
                hideSdlIme()
            }
            return
        }
        // Desktop mods may enable text collection every frame. Only a confirmed
        // field click or the dedicated keyboard command may present the soft IME.
        val manual = request == IME_REQUEST_MANUAL
        if (!manual && request != IME_REQUEST_FIELD_CLICK) return
        if (!canUseGameIme(manual)) return
        if (gameImeRequested) {
            if (manual) gameIme = GameIme.MANUAL
            return
        }
        // A fresh field click may reopen the keyboard after Back.
        gameIme = if (manual) GameIme.MANUAL else GameIme.REQUESTED
        Log.i(IME_TAG, "Game IME show requested ($request)")
        if (!showSdlIme()) gameIme = GameIme.IDLE
    }

    private fun observeGameIme(visible: Boolean, back: Boolean = false, keyboardTop: Int = 0) {
        val surface = sdlSurface()
        val coverage = if (visible && surface != null && surface.height > 0) {
            val location = IntArray(2)
            surface.getLocationInWindow(location)
            ((surface.height + location[1] - keyboardTop).toFloat() / surface.height).coerceIn(0f, 1f)
        } else 0f
        val dismissed = !visible && gameImeRequested &&
            (back || (lastGameImeVisible == true && sdlEditorFocused()))
        if (visible == lastGameImeVisible && coverage == lastImeCoverage && !dismissed) return
        lastImeCoverage = coverage
        lastGameImeVisible = visible
        if (dismissed) {
            gameIme = GameIme.DISMISSED
            Log.i(IME_TAG, "Game IME dismissed by user")
            clearSdlKeyboardShown()
            // Release SDL's dummy editor even if the managed code never sends Disable.
            hideSdlIme()
        }
        AndroidBridge.postImeVisibility(visible, dismissed, coverage)
    }

    fun onGameEditorDone() {
        // Enter is already queued in SDL. A user-dismissal event here could
        // close chat before Terraria reads the committed message.
        if (gameImeRequested) requestGameIme(0)
    }

    fun onSoftKeyboardBack(): Boolean {
        // Fullscreen SDL has no IME visibility insets on Android 9 and 10.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || !shouldShowTextInput()) return false
        observeGameIme(false, back = true)
        return true
    }

    fun updateStartupStatus(detail: String, progressPercent: Int) {
        // The bridge records before posting. An older UI callback must not rewind the journal.
        if (isFinishing || isDestroyed || !startupVisible) return
        val displayDetail = displayStartupDetail(detail)
        recordStartupDetail(displayDetail)
        overlay?.recordDetail(displayDetail)
        val effectivePercent = if (progressPercent in 0..100) {
            startupLastPercent = maxOf(startupLastPercent, progressPercent)
            startupLastPercent
        } else {
            -1
        }
        startupProgressBar?.progress = startupLastPercent
        startupPercentText?.text = "$startupLastPercent%"
        startupStatusText?.text = displayDetail
        modReloadOverlay?.updateColdBootStatus(displayDetail, startupLastPercent)
        launchProgress?.send(
            0,
            Bundle().apply {
                putString("detail", displayDetail)
                if (effectivePercent >= 0) putInt("progress", effectivePercent)
            },
        )
    }

    private fun recordStartupDetail(detail: String) {
        if (startupHistory.lastOrNull() != detail) {
            startupHistory.addLast(detail.take(8000))
            if (startupHistory.size > 30) startupHistory.removeFirst()
        }
    }

    fun recordStartupStatus(detail: String) {
        val displayDetail = displayStartupDetail(detail)
        synchronized(startupStatusLock) {
            latestDetail = displayDetail
            crashSession?.let { GameCrashReports.progress(it)?.record(displayDetail) }
        }
    }

    fun flushStartupStatus() {
        crashSession?.let { GameCrashReports.progress(it)?.flush() }
    }

    private fun displayStartupDetail(detail: String): String {
        val separator = detail.indexOf('\n')
        val token = if (separator >= 0) detail.substring(0, separator) else detail
        val resource = when (token) {
            "tml-pocket:status:initializing-terraria" -> R.string.launch_tml_initializing
            "tml-pocket:status:mods-loading" -> R.string.launch_mods_loading
            "tml-pocket:status:mods-configuring" -> R.string.launch_mods_configuring
            "tml-pocket:status:mods-finishing" -> R.string.launch_mods_finishing
            else -> null
        } ?: return detail
        val label = startupStringsContext?.getString(resource) ?: getString(resource)
        return if (separator < 0) label else label + detail.substring(separator)
    }

    fun recordUserExit() {
        userRequestedExit = true
        app.com.tmlpocket.feature.renderers.TurnipDriver.clearPendingLaunch()
        crashSession?.let { GameCrashReports.userExit(this, it) }
    }

    private fun removeStartupView() {
        (startupView?.parent as? ViewGroup)?.removeView(startupView)
        startupView = null
        startupStatusText = null
        startupProgressBar = null
        startupPercentText = null
    }

    fun markRendererFirstFrame() {
        if (rendererFirstFrame) return
        rendererFirstFrame = true
        app.com.tmlpocket.feature.renderers.TurnipDriver.markFirstFrame()
        crashSession?.let { GameCrashReports.firstFrame(this, it) }
    }

    private fun ensureModReloadOverlay(): ModReloadOverlay =
        modReloadOverlay ?: ModReloadOverlay(
            this,
            intent.getStringExtra("modsDir").orEmpty(),
            onCancel = { cancelActiveModLoad() },
            onFinished = {
                coldBootRevealing = false
                releaseModReloadOverlay()
                updateGameWindowVisibility()
            },
        ).also {
            modReloadOverlay = it
            addContentView(it, ViewGroup.LayoutParams(-1, -1))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.decorView.requestApplyInsets()
            }
        }

    private fun releaseModReloadOverlay() {
        val current = modReloadOverlay ?: return
        modReloadOverlay = null
        current.release()
    }

    private fun cancelActiveModLoad() {
        if (!bridgeAttached || modLoadCancelSent) return
        modLoadCancelSent = true
        app.com.tmlpocket.feature.renderers.TurnipDriver.clearPendingLaunch()
        modReloadOverlay?.markCancelling()
        // AndroidLauncherAction.Cancel == 3
        AndroidBridge.postLauncherAction(3)
    }

    internal fun updateModLoadState(snapshot: app.com.tmlpocket.feature.launcher.ui.ModLoadSnapshot) {
        if (isFinishing || isDestroyed) return
        if (snapshot.active) {
            if (!modLoadSessionActive) {
                modLoadSessionActive = true
                modLoadCancelSent = snapshot.cancelling
            } else if (modLoadLastStage < 5 && snapshot.isShaderStage && !snapshot.cancelling) {
                modLoadCancelSent = false
            } else if (snapshot.cancelling) {
                modLoadCancelSent = true
            }
            modLoadLastStage = snapshot.stage
        } else {
            modLoadSessionActive = false
            modLoadCancelSent = false
            modLoadLastStage = -1
            lastModLoadError = snapshot.error
        }

        if (startupVisible) {
            bootModLoadActive = snapshot.active
            if (snapshot.active) {
                val detail = ensureModReloadOverlay().localizedDetail(snapshot)
                recordStartupDetail(detail)
                overlay?.recordDetail(detail)
                if (snapshot.percent in 0..100) {
                    startupLastPercent = maxOf(startupLastPercent, snapshot.percent)
                }
                startupProgressBar?.progress = startupLastPercent
                startupPercentText?.text = "$startupLastPercent%"
                startupStatusText?.text = detail
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ensureModReloadOverlay().updateColdBootModLoad(
                        snapshot,
                        cancelling = snapshot.cancelling || modLoadCancelSent,
                    )
                } else {
                    ensureModReloadOverlay().showBootCancel(
                        cancelling = snapshot.cancelling || modLoadCancelSent,
                        skippable = snapshot.isShaderStage,
                    )
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    modReloadOverlay?.clearColdBootCancel()
                } else {
                    modReloadOverlay?.hideBootCancel()
                }
            }
            launchProgress?.send(0, snapshot.toBundle())
            return
        }

        // In-game "Reload Mods" (startup already dismissed, GameHostActivity is opaque)
        if (snapshot.active) {
            ensureModReloadOverlay().updateReload(snapshot)
            updateGameWindowVisibility()
        } else {
            modReloadOverlay?.startReloadExit(fast = snapshot.error)
        }
    }

    fun hideStartupStatus() {
        markRendererFirstFrame()
        if (!lastModLoadError && !failed) {
            recordStartupStatus(GameCrashReports.STAGE_RUNNING)
        }
        flushStartupStatus()
        startupVisible = false
        bootModLoadActive = false
        modLoadSessionActive = false
        modLoadCancelSent = false
        modLoadLastStage = -1
        if (bridgeAttached) AndroidBridge.setStartupLoading(false)
        val fastReveal = lastModLoadError || failed
        val revealBundle = Bundle().apply { putBoolean("fast", fastReveal) }
        launchProgress?.send(RESULT_FADE_MUSIC, revealBundle)
        bootMusicPlayer?.fadeOutAndRelease(if (fastReveal) 140L else 360L)
        bootMusicPlayer = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            coldBootRevealing = true
            ensureModReloadOverlay().startColdBootReveal(fast = fastReveal)
            updateGameWindowVisibility()
            if (highRefreshRateEnabled != false && GameRuntime.isHyperOs()) {
                window.decorView.post { requestHighRefresh() }
            }
            window.decorView.post { launchProgress?.send(RESULT_FIRST_FRAME, revealBundle) }
        } else {
            val view = startupView
            updateGameWindowVisibility()
            if (view != null && !fastReveal) {
                view.animate()
                    .alpha(0f)
                    .scaleX(1.04f)
                    .scaleY(1.04f)
                    .setDuration(360L)
                    .withEndAction {
                        removeStartupView()
                        updateGameWindowVisibility()
                    }
                    .start()
            } else {
                removeStartupView()
            }
            window.decorView.post { launchProgress?.send(RESULT_FIRST_FRAME, revealBundle) }
        }
    }

    // Move only the SDL surface offscreen while the translucent activity shows launcher progress.
    fun updateGameWindowVisibility() {
        val overlayInteractive = overlay?.interactive == true
        val reloadBusy = modReloadOverlay?.isReloadActive == true
        val visible = !startupVisible || failed || overlayInteractive
        toolsOverlay?.visibility = if (!startupVisible && !coldBootRevealing && !reloadBusy && !failed && !overlayInteractive) View.VISIBLE else View.GONE
        startupView?.visibility = if (startupVisible && !failed && !overlayInteractive) View.VISIBLE else View.GONE
        sdlSurface()?.let { surface ->
            val offscreenX = ((surface.parent as? View)?.width?.takeIf { it > 0 } ?: surface.width).toFloat()
            surface.translationX = if (visible) 0f else offscreenX
        }
    }

    internal fun updateSurfaceAspect(width: Int, height: Int) {
        val nextW = if (width > 0 && height > 0) maxOf(width, height) else 0
        val nextH = if (width > 0 && height > 0) minOf(width, height) else 0
        if (surfaceAspectWidth == nextW && surfaceAspectHeight == nextH) return
        surfaceAspectWidth = nextW
        surfaceAspectHeight = nextH
        applySurfaceAspectLayout()
    }

    internal fun activeSurfaceDisplaySize(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
        val targetW = surfaceAspectWidth
        val targetH = surfaceAspectHeight
        if (!keepAspectRatio || decoupledWorldScaleActive || targetW <= 0 || targetH <= 0) {
            return rawWidth to rawHeight
        }
        val parent = sdlSurface()?.parent as? View
        val (containerW, containerH) = if (parent != null && parent.width >= parent.height && parent.height > 0) {
            parent.width to parent.height
        } else {
            maxOf(rawWidth, rawHeight) to minOf(rawWidth, rawHeight)
        }
        return GameSurfacePolicy.computeFittedSurfaceSize(containerW, containerH, targetW, targetH)
    }

    private fun currentWindowBounds(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }

    private fun applySurfaceAspectLayout(overrideW: Int = 0, overrideH: Int = 0) {
        val surface = sdlSurface() ?: return
        val parent = surface.parent as? View
        val (containerW, containerH) = when {
            overrideW > 0 && overrideH > 0 -> overrideW to overrideH
            parent != null && parent.width > 0 && parent.height > 0 -> parent.width to parent.height
            else -> currentWindowBounds()
        }
        val targetW = surfaceAspectWidth
        val targetH = surfaceAspectHeight
        // Keep MATCH_PARENT while transiently portrait so SDLSurface's portrait-skip guard stays intact.
        val shouldFit = keepAspectRatio && !decoupledWorldScaleActive &&
            targetW > 0 && targetH > 0 &&
            containerW >= containerH && containerH > 0
        val (desiredW, desiredH) = if (shouldFit) {
            val (fittedW, fittedH) = GameSurfacePolicy.computeFittedSurfaceSize(containerW, containerH, targetW, targetH)
            if (fittedW == containerW && fittedH == containerH) {
                ViewGroup.LayoutParams.MATCH_PARENT to ViewGroup.LayoutParams.MATCH_PARENT
            } else {
                fittedW to fittedH
            }
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT to ViewGroup.LayoutParams.MATCH_PARENT
        }
        val existing = surface.layoutParams as? RelativeLayout.LayoutParams
        val centered = desiredW != ViewGroup.LayoutParams.MATCH_PARENT || desiredH != ViewGroup.LayoutParams.MATCH_PARENT
        val existingCentered = existing != null && existing.getRule(RelativeLayout.CENTER_IN_PARENT) == RelativeLayout.TRUE
        if (existing != null && existing.width == desiredW && existing.height == desiredH && existingCentered == centered) {
            return
        }
        surface.layoutParams = RelativeLayout.LayoutParams(desiredW, desiredH).apply {
            if (centered) addRule(RelativeLayout.CENTER_IN_PARENT)
        }
        if (centered) {
            Log.i(TAG, "Aspect-fitted SDL surface: ${desiredW}x${desiredH} inside ${containerW}x${containerH} (target=${targetW}x${targetH})")
        }
    }

    protected var isSdlFullscreen = true
        private set

    @Suppress("DEPRECATION")
    protected fun applySdlWindowStyle(fullscreen: Boolean) {
        isSdlFullscreen = fullscreen
        if (fullscreen) {
            enterImmersiveMode()
            return
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(true)
            window.insetsController?.show(WindowInsets.Type.systemBars())
        }
    }

    fun enterImmersiveMode() {
        // A focus change, resume or delayed SDL callback must not undo a fullscreen exit.
        if (!isSdlFullscreen) return
        window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                hide(WindowInsets.Type.systemBars())
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewOwners.controller.performSave(outState)
    }

    override fun onStart() {
        sdlOnStart()
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onStop() {
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        sdlOnStop()
    }

    override fun onPause() {
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        bootMusicPlayer?.pause()
        modReloadOverlay?.pauseMusic()
        inlineName.close()
        activityResumed = false
        resetInputDevices()
        if (!sdlLoadFailed() && sdlHasFocus() && !hasWindowFocus()) {
            clearSdlFocus()
            if (bridgeAttached) AndroidBridge.postFocus(false)
        }
        if (bridgeAttached) {
            AndroidBridge.onActivityPaused(this)
            AndroidBridge.postLifecycle(true)
        }
        app.com.tmlpocket.feature.renderers.TurnipDriver.onActivityPaused()
        DiscordPresence.hide()
        sdlOnPause()
    }

    override fun onResume() {
        activityResumed = true
        bootMusicPlayer?.resume()
        modReloadOverlay?.resumeMusic()
        sdlOnResume()
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        enterImmersiveMode()
        app.com.tmlpocket.feature.renderers.TurnipDriver.onActivityResumed()
        if (bridgeAttached) {
            AndroidBridge.onActivityResumed(this)
            AndroidBridge.postLifecycle(false)
        }
        DiscordPresence.show()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        val keepFocusForIme = !hasFocus && shouldKeepFocusForTextInput()
        if (!hasFocus && !keepFocusForIme) {
            resetInputDevices()
        }
        sdlOnWindowFocusChanged(hasFocus)
        if (startupVisible) Log.i(TAG, "Startup window focus=$hasFocus alpha=${window.attributes.alpha} flags=0x${window.attributes.flags.toString(16)}")
        if (hasFocus) {
            if (!sdlLoadFailed()) sdlSurface()?.visibility = View.VISIBLE
            enterImmersiveMode()
            val wantHighRefresh = highRefreshRateEnabled ?: LauncherSettings(this).read().let { prefs ->
                cachedGameFrameRateCap = prefs.optInt("gameFrameRateCap", 60)
                prefs.optBoolean("highRefreshRate", true).also { highRefreshRateEnabled = it }
            }
            if (sdlSurface() != null && wantHighRefresh) requestHighRefresh()
            overlay?.takeIf { it.interactive }?.requestFocus()
        }
        if (bridgeAttached && !keepFocusForIme) AndroidBridge.postFocus(hasFocus)
    }

    @Suppress("DEPRECATION")
    private fun requestHighRefresh() {
        runCatching {
            val display = windowManager.defaultDisplay
            val current = display.mode
            val sameResolution = display.supportedModes.filter {
                it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
            }
            val frameCap = cachedGameFrameRateCap ?: LauncherSettings(this).read().optInt("gameFrameRateCap", 60).also {
                cachedGameFrameRateCap = it
            }
            val preferredRate = selectPreferredRefreshRate(sameResolution.map { it.refreshRate }, frameCap) ?: return
            val best = sameResolution.minByOrNull { kotlin.math.abs(it.refreshRate - preferredRate) } ?: return
            val params = window.attributes
            if (params.preferredDisplayModeId != best.modeId || params.preferredRefreshRate != best.refreshRate) {
                params.preferredDisplayModeId = best.modeId
                params.preferredRefreshRate = best.refreshRate
                window.attributes = params
            }
            val surface = org.libsdl.app.SDLActivity.getNativeSurface() ?: return
            val compatibility = if (GameRuntime.isHyperOs())
                android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            else
                android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
            if (surface.isValid && Build.VERSION.SDK_INT >= 31)
                surface.setFrameRate(best.refreshRate, compatibility, android.view.Surface.CHANGE_FRAME_RATE_ALWAYS)
            else if (surface.isValid && Build.VERSION.SDK_INT >= 30)
                surface.setFrameRate(best.refreshRate, compatibility)
            Log.i(TAG, "Game display requested=${best.refreshRate} Hz (cap=$frameCap, hyperOs=${GameRuntime.isHyperOs()}) observed=${display.refreshRate} Hz")
        }.onFailure { Log.w(TAG, "Game refresh rate request failed", it) }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (startupVisible && !failed && overlay?.interactive != true) {
            if (bootModLoadActive) modReloadOverlay?.dispatchTouchEvent(event)
            return true
        }
        if (modReloadOverlay?.isReloadActive == true && !failed && overlay?.interactive != true) {
            modReloadOverlay?.dispatchTouchEvent(event)
            return true
        }
        inlineName.outside(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Android synthesizes KEYCODE_BACK/FORWARD for physical mouse right/side clicks; never treat those as Android Back.
        val isMouseSource = (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (isMouseSource && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_FORWARD)) {
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            !isSdlJoystick(event.deviceId)) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) handleGameBack()
            return true
        }
        overlay?.takeIf { it.interactive }?.let { return it.dispatchKeyEvent(event) }
        if (startupVisible && !failed) return true
        if (inlineName.active) return window.superDispatchKeyEvent(event)
        if (bridgeAttached && activityResumed && hasWindowFocus() && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            !isSdlJoystick(event.deviceId) &&
            !isIgnoredHardwareKeyCode(event.keyCode) &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) && (event.flags and KeyEvent.FLAG_SOFT_KEYBOARD) == 0 &&
            event.device?.let { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } == true) {
            inputDevices.keyboard(event.deviceId)
        }
        if (bridgeAttached) AndroidBridge.postKey(event)
        return sdlDispatchKeyEvent(event)
    }

    @Deprecated("Android 13 and later use OnBackInvokedCallback")
    override fun onBackPressed() = handleGameBack()

    // SDL can ask Android to handle Back explicitly.
    fun superOnBackPressed() = handleGameBack()

    private fun handleGameBack() {
        if (inlineName.active) { inlineName.close(); return }
        if (overlay?.handleBack() == true) return
        if (bootModLoadActive || modReloadOverlay?.isReloadActive == true) {
            cancelActiveModLoad()
            return
        }
        if (!bridgeAttached || startupVisible || failed) return
        if (gameImeRequested) {
            observeGameIme(false, back = true)
            return
        }
        toolsOverlay?.toggleVisibility()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (bridgeAttached &&
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            NativeCoreClr.nativeReportMemoryTrim(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (bridgeAttached) {
            NativeCoreClr.nativeReportMemoryTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        AndroidBridge.postPermission(
            requestCode,
            grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }

    fun main() {
        try {
            val diagnose = crashSession?.let { GameCrashReports.startGameLog(this, it) } ?: false
            GameRuntime.launch(
                this,
                (intent.getStringArrayExtra("launcherArguments") ?: emptyArray()),
                diagnose,
                renderer = intent.getStringExtra("rendererPlugin"),
                engine = fna3d,
            )
            if (!userRequestedExit) {
                check(!startupVisible) { LauncherSettings(this).localizedContext().getString(R.string.game_exit_before_first_frame, latestDetail) }
            }
            crashSession?.let { GameCrashReports.normalExit(this, it) }
        } catch (failure: Throwable) {
            if (userRequestedExit) {
                Log.i(TAG, "Ignoring shutdown exception after user-requested game exit", failure)
                crashSession?.let { GameCrashReports.normalExit(this, it) }
                return
            }
            failed = true
            crashSession?.let { GameCrashReports.failed(this, it, failure) }
            Log.e(TAG, "Game launch failed", failure)
            runCatching {
                val directory = java.io.File(filesDir, "userdata/Logs").apply { mkdirs() }
                java.io
                    .File(directory, "launcher-startup.log")
                    .appendText("${java.util.Date()}\n${failure.stackTraceToString()}\n")
            }
            val dismissed = CountDownLatch(1)
            val detail = failure.message ?: latestDetail
            Handler(Looper.getMainLooper()).post {
                launchProgress?.send(RESULT_FADE_MUSIC, Bundle().apply { putBoolean("fast", true) })
                bootMusicPlayer?.releaseNow()
                bootMusicPlayer = null
                if (isFinishing || isDestroyed) dismissed.countDown()
                else {
                    failureDismissed = dismissed
                    startupVisible = true
                    releaseModReloadOverlay()
                    ensureOverlay().failed(detail) {
                        dismissed.countDown()
                        finish()
                    }
                }
            }
            try {
                dismissed.await()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun onDestroy() {
        resetInputDevices()
        if (bridgeAttached) getSystemService(InputManager::class.java).unregisterInputDeviceListener(this)
        documentSelection?.complete(null)
        documentSelection = null
        if (!failed) crashSession?.let { GameCrashReports.normalExit(this, it) }
        removeStartupView()
        bootMusicPlayer?.releaseNow()
        bootMusicPlayer = null
        releaseModReloadOverlay()
        toolsOverlay?.closeMenu()
        failureDismissed?.countDown()
        noticeBanner?.removeCallbacks(hideNoticeBanner)
        noticeBanner = null
        overlay?.release()
        overlay = null
        if (bridgeAttached) {
            unregisterReceiver(editorRejoin)
            AndroidBridge.detach(this)
        }
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        app.com.tmlpocket.feature.renderers.TurnipDriver.onActivityDestroyed()
        sdlOnDestroy()
        // CoreCLR and SDL cannot be initialized twice in this process.
        DiscordPresence.stop {
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 100)
        }
    }

    private fun ensureOverlay(): GameOverlay =
        overlay ?: GameOverlay(
            this,
            intent.getStringExtra("tmlVersion").orEmpty(),
            startupHistory.toList(),
        ).also {
            overlay = it
            addContentView(it, ViewGroup.LayoutParams(-1, -1))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.decorView.requestApplyInsets()
            }
        }

    internal fun releaseOverlayIfIdle() {
        val current = overlay ?: return
        if (current.interactive || isFinishing || isDestroyed) return
        overlay = null
        current.release()
        updateGameWindowVisibility()
    }

    fun showLibraryLoadError(detail: String?) {
        if (!failed) crashSession?.let { GameCrashReports.failed(this, it, IllegalStateException(detail)) }
        failed = true
        launchProgress?.send(RESULT_FADE_MUSIC, Bundle().apply { putBoolean("fast", true) })
        bootMusicPlayer?.releaseNow()
        bootMusicPlayer = null
        releaseModReloadOverlay()
        ensureOverlay().failed(detail.orEmpty()) { finish() }
    }

    private var propertySession: String? = null

    internal fun openControlProperties(token: String) {
        propertySession = token
        val editor = Intent(this, ControlPropertiesActivity::class.java).putExtra("session", token)
        try {
            startActivityForResult(editor, CONTROL_PROPERTIES)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not open control properties", error)
            propertySession = null
            NativeCoreClr.nativeEditorCommand("-" + token)
        }
    }

    private fun openDocument(mimeType: String) = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = mimeType
    }

    private fun pickerError(message: Int, cause: Throwable? = null) =
        IllegalStateException(LauncherSettings(this).localizedContext().getString(message), cause)

    // The worker owns the stream. The UI thread only opens and completes the chooser.
    private fun selectDocument(intent: Intent): Intent? {
        check(Looper.myLooper() != Looper.getMainLooper())
        val selection = CompletableFuture<Intent?>()
        runOnUiThread {
            when {
                isFinishing || isDestroyed -> selection.complete(null)
                documentSelection != null -> selection.completeExceptionally(pickerError(R.string.game_document_picker_busy))
                else -> {
                    documentSelection = selection
                    try {
                        startActivityForResult(intent, SELECT_DOCUMENT)
                    } catch (error: RuntimeException) {
                        documentSelection = null
                        selection.completeExceptionally(pickerError(R.string.game_document_picker_failed, error))
                    }
                }
            }
        }
        return try {
            selection.get()
        } catch (error: java.util.concurrent.ExecutionException) {
            throw (error.cause ?: error)
        }
    }

    internal fun pickInventoryPng(buffer: ByteArray): Int {
        val uri = try {
            val data = selectDocument(openDocument("image/png")) ?: return 0
            data.data ?: throw pickerError(R.string.game_document_picker_no_uri)
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Could not select inventory image", error)
            return -1
        }
        return readInventoryPng(buffer, { Log.w(TAG, "Could not read inventory image: ${it.javaClass.simpleName}") }) {
            contentResolver.openInputStream(uri)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SELECT_DOCUMENT) {
            val selection = documentSelection ?: return
            documentSelection = null
            when {
                resultCode == RESULT_CANCELED -> selection.complete(null)
                resultCode == RESULT_OK && data != null -> selection.complete(data)
                else -> selection.completeExceptionally(pickerError(R.string.game_document_picker_no_uri))
            }
            return
        }
        if (requestCode != CONTROL_PROPERTIES) return
        val token = propertySession ?: return
        propertySession = null
        val saved = resultCode == RESULT_OK && data?.getStringExtra("session") == token
        NativeCoreClr.nativeEditorCommand((if (saved) "+" else "-") + token)
    }

    fun restoreGameFocus() { sdlSurface()?.requestFocus() }

    fun showTextPrompt(title: String, password: Boolean, result: (String?) -> Unit) {
        if (!isFinishing && !isDestroyed) ensureOverlay().askForText(title, password, result) else result(null)
    }

    fun showNotice(message: String, long: Boolean) {
        val language = LauncherSettings(this).localizedContext().resources.configuration.locales[0].language
        showGameNotice(LauncherStrings(resources).translate(language, message), if (long) 1 else 0, -1, 0, 0)
    }

    fun showGameNotice(message: String, duration: Int, gravity: Int, xOffset: Int, yOffset: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { showGameNotice(message, duration, gravity, xOffset, yOffset) }
            return
        }
        if (isFinishing || isDestroyed) return
        val density = resources.displayMetrics.density
        val dp = { value: Int -> (value * density).roundToInt() }
        val banner = noticeBanner ?: GameNoticeView(this).apply {
            visibility = View.GONE
            noticeBanner = this
            addContentView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val position = if (gravity < 0) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.getAbsoluteGravity(gravity, banner.layoutDirection)
        val margin = dp(16)
        (banner.layoutParams as FrameLayout.LayoutParams).apply {
            this.gravity = position
            setMargins(margin, margin, margin, margin)
        }
        val horizontal = position and Gravity.HORIZONTAL_GRAVITY_MASK
        val vertical = position and Gravity.VERTICAL_GRAVITY_MASK
        banner.translationX = (if (horizontal == Gravity.RIGHT) -xOffset else xOffset).toFloat()
        banner.translationY = (if (vertical == Gravity.BOTTOM) -yOffset else yOffset).toFloat()
        banner.removeCallbacks(hideNoticeBanner)
        banner.message = message
        banner.bringToFront()
        banner.visibility = View.VISIBLE
        banner.requestLayout()
        banner.postDelayed(hideNoticeBanner, if (duration != 0) 3500L else 2000L)
    }

    fun messageboxShowMessageBox(
        flags: Int, title: String?, message: String?, buttonFlags: IntArray, buttonIds: IntArray,
        buttonTexts: Array<String>, colors: IntArray?,
    ): Int {
        if (buttonIds.isEmpty() || buttonIds.size != buttonFlags.size || buttonIds.size != buttonTexts.size ||
            Looper.myLooper() == Looper.getMainLooper()) return -1
        val chosen = CountDownLatch(1)
        var selection = -1
        runOnUiThread {
            if (isFinishing || isDestroyed) chosen.countDown()
            else ensureOverlay().choose(title.orEmpty(), message.orEmpty(), buttonTexts, buttonFlags, colors) { index ->
                selection = buttonIds.getOrElse(index) { -1 }
                chosen.countDown()
            }
        }
        return try {
            chosen.await()
            selection
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            -1
        }
    }

    companion object {
        private const val MOUSE_RELATIVE = -1
        private const val MOUSE_DISCONNECTED = -2
        private const val CONTROL_PROPERTIES = 16042
        private const val SELECT_DOCUMENT = 16043
        internal const val EXTRA_HIDE_SYSTEM_MOUSE_POINTER = "hideSystemMousePointer"
        internal const val EDITOR_REJOIN = "app.com.tmlpocket.REJOIN_LAYOUT_EDITOR"
        const val RESULT_FIRST_FRAME = 1
        const val RESULT_FADE_MUSIC = 2
        private const val TAG = "tMLPocketCoreClr"
        private const val IME_TAG = "tMLPocketIme"
        private const val IME_REQUEST_MANUAL = 3
        private const val IME_REQUEST_FIELD_CLICK = 4

        internal fun isIgnoredHardwareKeyCode(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_UNKNOWN,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_SLEEP,
            KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_SOFT_SLEEP,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_FOCUS,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_CLOSE,
            KeyEvent.KEYCODE_MEDIA_EJECT,
            KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
            KeyEvent.KEYCODE_MEDIA_TOP_MENU,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
            KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
            KeyEvent.KEYCODE_BRIGHTNESS_UP,
            KeyEvent.KEYCODE_NOTIFICATION,
            KeyEvent.KEYCODE_SYSRQ,
            -> true
            else -> false
        }

        internal fun shouldClearHardwareOnEdgeTapUp(
            downX: Float,
            downY: Float,
            upX: Float,
            upY: Float,
            tapSlopPx: Float,
        ): Boolean {
            val dx = upX - downX
            val dy = upY - downY
            return (dx * dx + dy * dy) <= tapSlopPx * tapSlopPx
        }

        /**
         * Selects the display refresh rate when `highRefreshRate=true`.
         * For `frameCap == 60`, prefer an exact >=2x integer harmonic (e.g. 120 Hz) before 60 Hz so
         * minor 17 ms frames slip to 25 ms instead of 33.3 ms (30 FPS cliff), while still falling
         * back to 60 Hz on 90 Hz panels to avoid 90/60 judder.
         */
        internal fun selectPreferredRefreshRate(rates: List<Float>, frameCap: Int): Float? {
            if (rates.isEmpty()) return null
            if (frameCap <= 0) return rates.maxOrNull()
            val targetHz = frameCap.toFloat()
            val exact = rates.filter { kotlin.math.abs(it - targetHz) <= 1.5f }
                .minByOrNull { kotlin.math.abs(it - targetHz) }
            val harmonic = rates.filter {
                val ratio = it / targetHz
                ratio >= 1.9f && kotlin.math.abs(ratio - ratio.roundToInt()) <= 0.05f
            }.minByOrNull { it }
            return if (frameCap == 60) {
                harmonic ?: exact ?: rates.maxOrNull()
            } else {
                exact ?: harmonic ?: rates.maxOrNull()
            }
        }
    }
}
