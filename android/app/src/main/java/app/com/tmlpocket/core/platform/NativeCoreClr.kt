package app.com.tmlpocket.core.platform

object NativeCoreClr {
    init {
        loadNativeLibrary("main")
    }

    @JvmStatic
    external fun nativeLaunch(
        assemblyPath: String,
        args: Array<String>,
        dotnetRoot: String
    ): Int

    @JvmStatic
    external fun nativeLastError(): String

    @JvmStatic
    external fun nativeChdir(path: String): Int

    @JvmStatic
    external fun nativeSetEnv(name: String, value: String): Int

    @JvmStatic
    external fun nativeHideSystemMousePointer(): Boolean

    @JvmStatic
    external fun nativeRequestControlEditor(editor: Int, waitForScene: Boolean): Boolean

    fun nativeEditorCommand(command: String): Boolean =
        nativePostEditorCommand(command.toByteArray(Charsets.UTF_8))

    @JvmStatic
    private external fun nativePostEditorCommand(command: ByteArray): Boolean

    @JvmStatic
    external fun nativeStartGameLog(path: String, diagnose: Boolean): Boolean

    @JvmStatic
    external fun nativeRegisterBridgeActivity(activity: android.app.Activity)

    @JvmStatic
    external fun nativeClearBridgeActivity()

    @JvmStatic
    external fun nativeSetAdpfPaused(paused: Boolean)

    @JvmStatic
    external fun nativeUpdateThermalState(pressureLevel: Int, headroom: Float)

    @JvmStatic
    external fun nativeReportMemoryTrim(level: Int)

    @JvmStatic
    external fun nativePostAndroidEvent(
        kind: Int,
        timestampNanos: Long,
        text: String?,
        keyCode: Int,
        pressed: Boolean,
        pointerId: Int,
        x: Float,
        y: Float,
        action: Int,
        focused: Boolean,
        paused: Boolean,
        requestCode: Int,
        granted: Boolean
    )
}
