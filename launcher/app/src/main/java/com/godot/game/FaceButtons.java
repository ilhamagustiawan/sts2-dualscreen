package com.godot.game;

import android.view.KeyEvent;

/**
 * Swaps A with B and X with Y on their way to the game, for handhelds whose
 * labels don't match the button the game acts on (the "Swap A/B and X/Y"
 * setting). The launcher's own screens keep Android's buttons.
 */
public final class FaceButtons {
    private FaceButtons() {}

    /** The key code to send instead of [keyCode]; other keys map to themselves. */
    public static int swap(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return KeyEvent.KEYCODE_BUTTON_B;
            case KeyEvent.KEYCODE_BUTTON_B: return KeyEvent.KEYCODE_BUTTON_A;
            case KeyEvent.KEYCODE_BUTTON_X: return KeyEvent.KEYCODE_BUTTON_Y;
            case KeyEvent.KEYCODE_BUTTON_Y: return KeyEvent.KEYCODE_BUTTON_X;
            default: return keyCode;
        }
    }

    /** [event] with its button swapped, or [event] itself when there is nothing to swap. */
    static KeyEvent swap(KeyEvent event) {
        int code = swap(event.getKeyCode());
        if (code == event.getKeyCode()) {
            return event;
        }
        // Same device and source, so the game still sees the same controller.
        return new KeyEvent(
            event.getDownTime(), event.getEventTime(), event.getAction(), code, event.getRepeatCount(),
            event.getMetaState(), event.getDeviceId(), event.getScanCode(), event.getFlags(), event.getSource());
    }
}
