package com.darwinmaps.app

import android.location.Location

/**
 * Drops the position readings that only wander. A phone that is not moving, above all indoors,
 * reports places tens of metres apart, which would push the arrow back and forth.
 */
class SteadyFix(private var kept: Location? = null) {
    /** A reading away from [kept] that is waiting for a second one to agree with it. */
    private var candidate: Location? = null

    /** Whether the traveller has really got to [next]. */
    fun accept(next: Location): Boolean {
        val last = kept
        // A receiver that measures walking speed or more, and is sure of itself, is believed.
        val moving = next.hasSpeed() && next.speed >= 1f && next.accuracy <= 25f
        if (last != null && !moving) {
            // Within its own margin of error, it has not moved.
            if (next.distanceTo(last) <= maxOf(8f, next.accuracy)) {
                candidate = null
                return false
            }
            // Further off, it has to stay there before it counts.
            val first = candidate
            if (first == null || next.distanceTo(first) > maxOf(8f, next.accuracy)) {
                candidate = next
                return false
            }
            if (next.elapsedRealtimeNanos - first.elapsedRealtimeNanos < 3e9) return false
        }
        kept = next
        candidate = null
        return true
    }
}
