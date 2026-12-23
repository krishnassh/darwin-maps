// Ported from Organic Maps (https://github.com/organicmaps/organicmaps), commit 563d104:
// libs/routing/turns_notification_manager.cpp and turns_sound_settings.cpp
// Copyright 2020 My.com B.V. (Mail.Ru Group), 2020-2026 Organic Maps Contributors.
// Licensed under the Apache License 2.0, see licenses/organic-maps-LICENSE.txt.
// Changed here: translated from C++ and Java to Kotlin and cut to what this app uses.

package com.darwinmaps.app

/** A turn ahead: [index] tells turns apart, [meters] is how far off it is. */
data class TurnAhead(val index: Int, val meters: Double, val instruction: String)

/**
 * Decides what to say and when: once some way ahead, in good time for the speed, and again at
 * the turn, with "then" for a turn that follows closely.
 */
class TurnNotifications(private val pedestrian: Boolean, private val imperial: Boolean) {
    private enum class Progress { Nothing, First, Second }

    private var progress = Progress.Nothing
    private var withThen = false
    private var nextIndex = 0
    private var secondIndex = 0

    /** Text to speak now, or null. [speed] is in metres a second. */
    fun generate(turns: List<TurnAhead>, speed: Double): String? {
        val first = turns.firstOrNull() ?: return null
        val sound = firstTurnSound(first, speed.coerceAtLeast(0.0))
        if (progress == Progress.Nothing || sound == null) return null

        val second = turns.getOrNull(1) ?: return sound
        var between = second.meters - first.meters
        if (between > SECOND_TURN_METERS) return sound
        if (between < NO_DISTANCE_METERS) between = 0.0
        withThen = true
        val then = if (between == 0.0) "Then, " else "Then, in ${spoken(rounded(between))}, "
        return "${sound.trimEnd('.')}. $then${second.instruction}"
    }

    /** Whether it is time to show the turn after the next one. */
    fun showSecondTurn(turns: List<TurnAhead>, speed: Double): Boolean {
        if (turns.size < 2) {
            secondIndex = 0
            return false
        }
        val (first, second) = turns
        if (first.index != secondIndex) secondIndex = 0
        else if (secondIndex != 0) return true
        if (second.meters - first.meters > SECOND_TURN_METERS) return false
        val start = turnDistance(speed.coerceAtLeast(0.0)) + pronounceDistance(speed.coerceAtLeast(0.0))
        if (first.meters > start) return false
        secondIndex = first.index
        return true
    }

    private fun firstTurnSound(turn: TurnAhead, speed: Double): String? {
        if (nextIndex != turn.index) {
            progress = Progress.Nothing
            nextIndex = turn.index
        }
        val pronounce = pronounceDistance(speed)
        if (progress == Progress.Nothing) {
            if (turn.meters <= MIN_METERS_TO_SAY) {
                // One turn follows shortly behind another.
                progress = Progress.First
                fastForward()
            } else if (turn.meters < turnDistance(speed) + pronounce) {
                if (withThen) {
                    fastForward()
                } else if (turn.meters - pronounce < 0) {
                    fastForward()
                } else {
                    progress = Progress.First
                    return "In ${spoken(rounded(turn.meters - pronounce))}, ${turn.instruction}"
                }
            }
            return null
        }
        if (progress == Progress.First && turn.meters < pronounce) {
            progress = Progress.Second
            fastForward()
            return turn.instruction
        }
        return null
    }

    private fun fastForward() {
        withThen = false
        if (progress == Progress.Nothing) progress = Progress.First
    }

    /** How far ahead a turn is first announced: 30 seconds of travel, within limits. */
    private fun turnDistance(speed: Double): Double {
        val min = if (imperial) 500 * METERS_PER_FOOT else 200.0
        val max = if (imperial) 5000 * METERS_PER_FOOT else 2000.0
        return (30 * speed).coerceIn(min, max)
    }

    /** How far is travelled while the prompt is being said. */
    private fun pronounceDistance(speed: Double) =
        if (pedestrian) (speed * 8).coerceIn(15.0, 25.0) else (speed * 8).coerceIn(35.0, 150.0)

    /** The next distance up that has a spoken form, in metres or feet. */
    private fun rounded(meters: Double): Int {
        val units = (if (imperial) meters / METERS_PER_FOOT else meters).toInt()
        val sounded = if (imperial) FEET else METERS
        return sounded.firstOrNull { it >= units } ?: sounded.last()
    }

    private fun spoken(units: Int) = when {
        imperial -> "$units feet"
        units == 1000 -> "1 kilometre"
        units == 1500 -> "1.5 kilometres"
        units == 2000 -> "2 kilometres"
        else -> "$units metres"
    }

    private companion object {
        const val SECOND_TURN_METERS = 400.0
        const val NO_DISTANCE_METERS = 50.0
        const val MIN_METERS_TO_SAY = 170.0
        const val METERS_PER_FOOT = 0.3048
        val METERS = listOf(200, 300, 400, 500, 600, 700, 800, 900, 1000, 1500, 2000)
        val FEET = listOf(500, 600, 700, 800, 900, 1000, 1500, 2000, 3000, 4000, 5000)
    }
}
