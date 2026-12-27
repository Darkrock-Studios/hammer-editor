package com.darkrockstudios.apps.hammer.android

import android.view.KeyEvent
import com.darkrockstudios.apps.hammer.common.components.actions.ActionDispatcher
import com.darkrockstudios.apps.hammer.common.components.actions.ChordKey
import com.darkrockstudios.apps.hammer.common.components.actions.ChordRepeats
import com.darkrockstudios.apps.hammer.common.components.actions.DoubleShiftDetector
import com.darkrockstudios.apps.hammer.common.components.actions.KeyChord

/**
 * The chord a key press makes, or null when it is no chord: any Alt (AltGr arrives as
 * Ctrl+Alt), Meta, or a key outside [ChordKey]. Lock keys are ignored.
 */
fun androidChord(keyCode: Int, metaState: Int): KeyChord? {
	if ((metaState and (KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK)) != 0) return null
	val chordKey = chordKeys[keyCode] ?: return null
	return KeyChord(
		chordKey,
		primary = (metaState and KeyEvent.META_CTRL_MASK) != 0,
		shift = (metaState and KeyEvent.META_SHIFT_MASK) != 0,
	)
}

/**
 * True when [actions] answered the key press; false means the host passes the event on. A press
 * with a [repeatCount] is a held key's auto-repeat, which [repeats] holds to the first press.
 */
fun dispatchProjectKey(
	actions: ActionDispatcher?,
	repeats: ChordRepeats,
	action: Int,
	keyCode: Int,
	metaState: Int,
	repeatCount: Int = 0,
): Boolean {
	if (actions == null || action != KeyEvent.ACTION_DOWN) return false
	return repeats.press(actions, keyCode, androidChord(keyCode, metaState), isRepeat = repeatCount > 0)
}

/**
 * Feeds [detector] one key event and opens the palette on a double Shift. Never consumes it.
 * Android strips FLAG_FROM_SYSTEM from keys an on-screen keyboard sends, where a double Shift is Caps Lock.
 */
fun feedDoubleShift(
	detector: DoubleShiftDetector,
	actions: ActionDispatcher?,
	action: Int,
	keyCode: Int,
	flags: Int,
	eventTimeMs: Long,
) {
	val isDown = when (action) {
		KeyEvent.ACTION_DOWN -> true
		KeyEvent.ACTION_UP -> false
		else -> return
	}
	val isHardware = flags and KeyEvent.FLAG_FROM_SYSTEM != 0
	val isShift = keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT
	detector.feed(isShift && isHardware, isDown, eventTimeMs, actions)
}

private fun ChordKey.through(last: ChordKey): List<ChordKey> = ChordKey.entries.subList(ordinal, last.ordinal + 1)

private val chordKeys: Map<Int, ChordKey> = buildMap {
	putAll((KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z).zip(ChordKey.A.through(ChordKey.Z)))
	putAll((KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9).zip(ChordKey.Digit0.through(ChordKey.Digit9)))
	putAll((KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9).zip(ChordKey.Digit0.through(ChordKey.Digit9)))
	putAll((KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12).zip(ChordKey.F1.through(ChordKey.F12)))
	put(KeyEvent.KEYCODE_PAGE_UP, ChordKey.PageUp)
	put(KeyEvent.KEYCODE_PAGE_DOWN, ChordKey.PageDown)
	put(KeyEvent.KEYCODE_ENTER, ChordKey.Enter)
	put(KeyEvent.KEYCODE_NUMPAD_ENTER, ChordKey.Enter)
	put(KeyEvent.KEYCODE_EQUALS, ChordKey.Equals)
	put(KeyEvent.KEYCODE_MINUS, ChordKey.Minus)
}
