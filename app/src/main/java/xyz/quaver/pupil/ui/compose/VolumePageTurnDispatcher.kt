/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Volume keys are delivered to the activity, never to the composition, so a
 * screen that can turn a page leaves what to do here for the activity to call.
 *
 * Screens stack: the topmost one decides, and a screen drawn over another
 * uncovers it again when it leaves. Registering `null` says the keys belong to
 * the system on this screen, so a full screen page cannot silently turn the
 * list underneath it.
 */
class VolumePageTurnDispatcher {

    class Registration internal constructor(
        internal var onTurn: ((Int) -> Unit)?,
        internal var forward: ScreenDirection,
    )

    private val registrations = mutableListOf<Registration>()

    /** Turns [delta] pages, answering whether a screen took the key. */
    fun turn(delta: Int): Boolean {
        val onTurn = registrations.lastOrNull()?.onTurn ?: return false

        onTurn(delta)

        return true
    }

    /**
     * Turns a page toward [direction] on screen: forward when the next page lies
     * that way, back when it lies the other way. Across the axis the pages run
     * along, right and down go forward.
     */
    fun turnToward(direction: ScreenDirection): Boolean {
        val forward = registrations.lastOrNull()?.forward ?: return false

        return turn(
            when (direction) {
                forward -> 1
                forward.opposite -> -1
                ScreenDirection.RIGHT, ScreenDirection.DOWN -> 1
                ScreenDirection.LEFT, ScreenDirection.UP -> -1
            }
        )
    }

    internal fun add(registration: Registration) = registrations.add(registration)

    internal fun remove(registration: Registration) = registrations.remove(registration)
}

enum class ScreenDirection {
    LEFT, RIGHT, UP, DOWN;

    val opposite: ScreenDirection
        get() = when (this) {
            LEFT -> RIGHT
            RIGHT -> LEFT
            UP -> DOWN
            DOWN -> UP
        }
}

val LocalVolumePageTurn = staticCompositionLocalOf { VolumePageTurnDispatcher() }

/**
 * Hands [onTurn] to the activity for as long as this screen is composed, or
 * takes the keys out of the app's hands entirely when it is `null`. [forward]
 * is where on screen the next page comes from, for the arrow keys.
 */
@Composable
fun VolumePageTurnHandler(
    forward: ScreenDirection = ScreenDirection.RIGHT,
    onTurn: ((Int) -> Unit)?,
) {
    val dispatcher = LocalVolumePageTurn.current
    val covered = LocalScreenCovered.current
    val registration = remember { VolumePageTurnDispatcher.Registration(onTurn, forward) }

    SideEffect {
        registration.onTurn = if (covered) null else onTurn
        registration.forward = forward
    }

    DisposableEffect(dispatcher, registration) {
        dispatcher.add(registration)

        onDispose { dispatcher.remove(registration) }
    }
}
