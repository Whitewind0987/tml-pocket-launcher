package app.com.tmlpocket.feature.game

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import org.libsdl.app.SDLSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameHostHardwareInputTest {
    @Test fun mouseAndTrackpadEventsBypassTouchRegardlessOfToolReporting() {
        for (source in listOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE,
            InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHSCREEN)) {
            for (tool in listOf(MotionEvent.TOOL_TYPE_MOUSE, MotionEvent.TOOL_TYPE_UNKNOWN, MotionEvent.TOOL_TYPE_FINGER)) {
                assertTrue(SDLSurface.isMouseSource(source, tool))
            }
        }
        assertTrue(SDLSurface.isMouseSource(InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_MOUSE))
        assertFalse(SDLSurface.isMouseSource(InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER))
        assertFalse(SDLSurface.isMouseSource(InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_UNKNOWN))
        assertFalse(SDLSurface.isMouseSource(InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(SDLSurface.isMouseSource(InputDevice.SOURCE_STYLUS, MotionEvent.TOOL_TYPE_ERASER))
    }

    @Test fun systemPointerHidingIsOptOutAndLimitedToRealMouseSources() {
        for (source in listOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE,
            InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHSCREEN)) {
            for (tool in listOf(MotionEvent.TOOL_TYPE_MOUSE, MotionEvent.TOOL_TYPE_UNKNOWN, MotionEvent.TOOL_TYPE_FINGER)) {
                assertTrue(SDLSurface.shouldHideSystemPointer(true, source, tool))
                assertFalse(SDLSurface.shouldHideSystemPointer(false, source, tool))
            }
        }
        assertTrue(SDLSurface.shouldHideSystemPointer(true, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_MOUSE))
        assertFalse(SDLSurface.shouldHideSystemPointer(true, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER))
        assertFalse(SDLSurface.shouldHideSystemPointer(true, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_UNKNOWN))
        assertFalse(SDLSurface.shouldHideSystemPointer(true, InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_STYLUS))
        assertFalse(SDLSurface.shouldHideSystemPointer(true, InputDevice.SOURCE_STYLUS, MotionEvent.TOOL_TYPE_ERASER))
    }

    @Test fun keyboardActivityAndRemovalPreserveMouseEdges() {
        val keys = mutableListOf<Boolean>()
        var resets = 0
        val devices = GameInputDevices({ keys.add(it) }, { resets++ })
        devices.mouse(10)
        devices.keyboard(20)
        devices.mouse(10)
        devices.keyboard(20)
        devices.remove(20)
        assertEquals(listOf(true, false), keys)
        assertEquals(0, resets)
        assertTrue(devices.active)
        devices.remove(10)
        assertEquals(1, resets)
        assertFalse(devices.active)
    }

    @Test fun mouseReplacementAndFocusLossReleaseOnlyTheOwners() {
        val keys = mutableListOf<Boolean>()
        var resets = 0
        val devices = GameInputDevices({ keys.add(it) }, { resets++ })
        devices.keyboard(9)
        devices.mouse(12)
        devices.mouse(13)
        devices.remove(12)
        assertEquals(1, resets)
        devices.remove(13)
        assertTrue(devices.active)
        assertEquals(listOf(true), keys)
        devices.mouse(9)
        devices.reset()
        devices.reset()
        assertEquals(3, resets)
        assertEquals(listOf(true, false), keys)
        assertFalse(devices.active)
    }

    @Test fun ignoresMediaHeadsetAndSystemKeyCodesForHardwareKbm() {
        val ignored = listOf(
            KeyEvent.KEYCODE_UNKNOWN,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_POWER,
        )
        for (code in ignored) {
            assertTrue("Expected keyCode=$code to be ignored", GameHostActivity.isIgnoredHardwareKeyCode(code))
        }

        val physicalTyping = listOf(
            KeyEvent.KEYCODE_W,
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_S,
            KeyEvent.KEYCODE_D,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_1,
        )
        for (code in physicalTyping) {
            assertFalse("Expected keyCode=$code to remain eligible", GameHostActivity.isIgnoredHardwareKeyCode(code))
        }
    }

    @Test fun edgeTapClearsHardwareModeWhileEdgeSwipeDoesNot() {
        assertTrue(GameHostActivity.shouldClearHardwareOnEdgeTapUp(10f, 10f, 14f, 12f, 20f))
        assertTrue(GameHostActivity.shouldClearHardwareOnEdgeTapUp(10f, 10f, 30f, 10f, 20f))
        assertFalse(GameHostActivity.shouldClearHardwareOnEdgeTapUp(10f, 10f, 45f, 10f, 20f))
        assertFalse(GameHostActivity.shouldClearHardwareOnEdgeTapUp(10f, 10f, 10f, 80f, 20f))
    }

    @Test fun highRefreshPrefers120HzHarmonicForSixtyFpsCap() {
        assertEquals(120f, GameHostActivity.selectPreferredRefreshRate(listOf(60f, 120f, 144f), 60))
        assertEquals(120f, GameHostActivity.selectPreferredRefreshRate(listOf(60f, 120f), 60))
        assertEquals(60f, GameHostActivity.selectPreferredRefreshRate(listOf(60f, 90f), 60))
        assertEquals(120f, GameHostActivity.selectPreferredRefreshRate(listOf(60f, 120f, 144f), 120))
        assertEquals(144f, GameHostActivity.selectPreferredRefreshRate(listOf(60f, 120f, 144f), 0))
    }
}
