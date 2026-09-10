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

package xyz.quaver.pupil.ui

import android.app.Activity
import android.content.Intent
import android.view.View
import com.google.android.material.snackbar.Snackbar
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.Preferences

const val VOLUME_PAGE_TURN = "volume_page_turn"

private const val VOLUME_PAGE_TURN_NOTICE = "volume_page_turn_notice"

val volumePageTurnEnabled: Boolean
    get() = Preferences[VOLUME_PAGE_TURN, true]

/**
 * Says what the volume keys just did, the first time they do it — in the reader
 * or in the gallery list, whichever the reader meets first — and offers the way
 * out of it.
 */
fun Activity.showVolumePageTurnNotice(anchor: View) {
    if (Preferences[VOLUME_PAGE_TURN_NOTICE, false]) return

    Preferences[VOLUME_PAGE_TURN_NOTICE] = true

    val notice = Snackbar
        .make(anchor, R.string.volume_page_turn_notice, Snackbar.LENGTH_INDEFINITE)
        .setAction(R.string.settings_title) {
            startActivity(
                Intent(this, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_HIGHLIGHT_PREFERENCE, VOLUME_PAGE_TURN)
            )
        }

    // Said once per install and never again, so it waits to be read instead of
    // timing out. A tap anywhere on it puts it away -- the reader's
    // CoordinatorLayout also gives it a swipe, which the Compose screen's
    // content view cannot.
    notice.view.setOnClickListener { notice.dismiss() }

    notice.show()
}
