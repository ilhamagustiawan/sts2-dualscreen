package dev.sts2ds.launcher

import android.view.KeyEvent
import com.godot.game.FaceButtons
import org.junit.Assert.assertEquals
import org.junit.Test

class FaceButtonsTest {
    @Test
    fun swapsBothPairs() {
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, FaceButtons.swap(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, FaceButtons.swap(KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, FaceButtons.swap(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(KeyEvent.KEYCODE_BUTTON_X, FaceButtons.swap(KeyEvent.KEYCODE_BUTTON_Y))
    }

    @Test
    fun leavesOtherKeysAlone() {
        for (key in listOf(KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_A)) {
            assertEquals(key, FaceButtons.swap(key))
        }
    }
}
