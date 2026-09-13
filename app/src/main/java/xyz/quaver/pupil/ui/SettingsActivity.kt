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

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.core.graphics.Insets
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceFragmentCompat
import xyz.quaver.pupil.R
import xyz.quaver.pupil.ui.fragment.SettingsFragment

class SettingsActivity : BaseActivity() {

    companion object {
        const val EXTRA_HIGHLIGHT_PREFERENCE = "highlight_preference"
    }

    private var contentInsets = Insets.NONE

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.settings_activity)

        // Every preference screen is swapped into the same container, so the
        // insets are applied here rather than repeated in all four fragments.
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?,
                ) {
                    if (f is PreferenceFragmentCompat) insetPreferenceList(f)
                }
            },
            true,
        )

        supportFragmentManager
            .beginTransaction()
            .replace(R.id.settings, SettingsFragment().apply {
                arguments = intent.getStringExtra(EXTRA_HIGHLIGHT_PREFERENCE)?.let {
                    bundleOf(EXTRA_HIGHLIGHT_PREFERENCE to it)
                }
            })
            .commit()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        applyWindowInsets()
    }

    // AppCompat offsets the action bar for the status bar but leaves the strip
    // above it transparent, so the first preference would sit on the clock.
    private fun applyWindowInsets() {
        val scrim = findViewById<View>(R.id.status_bar_scrim)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, insets ->
            contentInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )

            // The insets handed to the content already include the action bar's
            // own height, so the status bar has to be read off the window.
            val statusBar = ViewCompat.getRootWindowInsets(view)
                ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0

            scrim.updateLayoutParams { height = statusBar }

            supportFragmentManager.fragments
                .filterIsInstance<PreferenceFragmentCompat>()
                .forEach(::insetPreferenceList)

            insets
        }
    }

    // Padding is written straight from the last dispatch rather than through a
    // listener on the list itself. A screen opened later is built long after
    // the window's insets have settled, and nothing dispatches them again —
    // not even requestApplyInsets — so a listener there would never fire.
    private fun insetPreferenceList(fragment: PreferenceFragmentCompat) {
        val list = fragment.listView ?: return

        // clipToPadding is off so the list still scrolls under the bars; the
        // padding is what lets the first and last preference clear them.
        list.clipToPadding = false
        list.updatePadding(
            left = contentInsets.left,
            top = contentInsets.top,
            right = contentInsets.right,
            bottom = contentInsets.bottom,
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> onBackPressed()
        }

        return true
    }
}