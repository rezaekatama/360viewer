@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") // The framework preference screen avoids pulling in AndroidX for one list.

package com.viewer360.app

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.preference.EditTextPreference
import android.preference.ListPreference
import android.preference.MultiSelectListPreference
import android.preference.Preference
import android.preference.PreferenceCategory
import android.preference.PreferenceFragment
import android.preference.PreferenceGroup
import android.preference.SwitchPreference
import android.provider.Settings
import android.text.InputType
import android.widget.Toast
import com.viewer360.core.CameraId
import com.viewer360.core.NumberPlate

class SettingsActivity : ToolActivity() {
    private lateinit var exchange: ConfigExchange

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        exchange = ConfigExchange(this) { fragmentManager.beginTransaction().replace(android.R.id.content, Page()).commit() }
        if (savedInstanceState == null) fragmentManager.beginTransaction().replace(android.R.id.content, Page()).commit()
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CarPlayDirections.REQUEST) app.navigation.carPlay.answered()
        else exchange.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        if (requestCode == CarPlayDirections.REQUEST) app.navigation.carPlay.answered()
        if (requestCode == GpsSpeed.REQUEST) GpsSpeed.answered(this, permissions.firstOrNull(), grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }

    class Page : PreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {
        private lateinit var overlay: Preference
        private lateinit var carPlay: Preference
        private lateinit var maps: Preference
        private lateinit var gps: Preference
        private var original: SwitchPreference? = null
        private val exchange get() = (activity as SettingsActivity).exchange

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            preferenceManager.sharedPreferencesName = Prefs.FILE
            val screen = preferenceManager.createPreferenceScreen(activity)
            preferenceScreen = screen

            category(screen, R.string.cat_tools) {
                link(R.string.auto_calibration, R.string.auto_calibration_sum) { startActivity(Intent(activity, AutoCalibrationActivity::class.java)) }
                link(R.string.calibration, R.string.calibration_sum) { startActivity(Intent(activity, CalibrationActivity::class.java)) }
                link(R.string.import_title, R.string.import_sum) { exchange.start(export = false) }
                link(R.string.export_title, R.string.export_sum) { exchange.start(export = true) }
                link(R.string.pack_title, R.string.pack_sum) {
                    startActivity(Intent(activity, AutoCalibrationActivity::class.java).putExtra(AutoCalibrationActivity.EXTRA_PACKAGE, true))
                }
                if (OriginalApp.canSwitch(activity)) {
                    original = add(SwitchPreference(activity), null, R.string.pref_replace) {
                        it.isPersistent = false
                        it.setSummary(R.string.pref_replace_sum)
                        it.setOnPreferenceChangeListener { _, replace ->
                            if (replace as Boolean) OriginalApp.offerReplacing(activity, ::showOriginal)
                            else OriginalApp.offerRestoring(activity, ::showOriginal)
                            false // showOriginal() sets it to what is really the case
                        }
                    }
                }
                link(R.string.diagnostics) { startActivity(Intent(activity, DiagnosticsActivity::class.java)) }
            }
            category(screen, R.string.cat_display) {
                list(Prefs.LAYOUT, R.string.pref_layout, resources.getStringArray(R.array.layouts))
                switch(Prefs.TRAJECTORY, R.string.pref_trajectory, true)
                switch(Prefs.INVERT_STEERING, R.string.pref_invert_steering, false, R.string.pref_invert_steering_sum)
                number(Prefs.WHEEL_ANGLE, R.string.pref_wheel_angle, 35, 5..60)
                switch(Prefs.RADAR, R.string.pref_radar, true)
                switch(Prefs.MIRROR_REAR, R.string.pref_mirror_rear, true)
                list(Prefs.MODEL, R.string.pref_model, resources.getStringArray(R.array.car_models))
                list(Prefs.PAINT, R.string.pref_paint, resources.getStringArray(R.array.paints), Prefs.DEFAULT_PAINT)
                switch(Prefs.TRANSPARENT, R.string.pref_transparent, false)
                text(Prefs.PLATE, R.string.pref_plate, R.string.pref_plate_hint, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, NumberPlate::cleanText)
                text(Prefs.PLATE_EXPIRY, R.string.pref_plate_expiry, R.string.pref_plate_expiry_hint, 0) {
                    NumberPlate.cleanExpiry(it) ?: null.also { toast(getString(R.string.plate_expiry_invalid)) }
                }
                list(Prefs.PLATE_COLOUR, R.string.pref_plate_colour, resources.getStringArray(R.array.plate_colours))
                switch(Prefs.BACKDROP, R.string.pref_backdrop, false, R.string.pref_backdrop_sum)
            }
            category(screen, R.string.cat_blind) {
                switch(Prefs.BLIND_VIEW, R.string.pref_blind_view, true, R.string.pref_blind_view_sum)
                switch(Prefs.BLIND_DETECTION, R.string.pref_blind_detection, false, R.string.pref_blind_detection_sum)
                switch(Prefs.BLIND_SOUND, R.string.pref_blind_sound, true)
            }
            category(screen, R.string.cat_navigation) {
                switch(Prefs.NAVIGATION_CARD, R.string.pref_navigation, true, R.string.pref_navigation_sum)
                carPlay = link(R.string.pref_navigation_carplay, action = ::linkCarPlay)
                maps = link(R.string.pref_navigation_maps) {
                    runCatching { startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
                        .onFailure { toast(getString(R.string.navigation_no_screen)) }
                }
            }
            category(screen, R.string.cat_trigger) {
                switch(Prefs.SERVICE, R.string.pref_service, true)
                overlay = link(R.string.pref_overlay) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
                }
                gps = link(R.string.pref_gps) { GpsSpeed.ask(activity) }
                switch(Prefs.ON_TURN, R.string.pref_on_turn, true)
                switch(Prefs.ON_HAZARD, R.string.pref_on_hazard, true)
                switch(Prefs.ON_DOOR, R.string.pref_on_door, true)
                number(Prefs.RADAR_CM, R.string.pref_radar_cm, 0, 0..250)
                number(Prefs.TURN_SPEED, R.string.pref_turn_speed, 0, 0..200)
                number(Prefs.CLOSE_SPEED, R.string.pref_close_speed, 0, 0..200)
                number(Prefs.REVERSE_HOLD, R.string.pref_reverse_hold, 2, 0..60)
                number(Prefs.TURN_HOLD, R.string.pref_turn_hold, 2, 0..60)
                list(Prefs.GPIO, R.string.pref_gpio, resources.getStringArray(R.array.gpio_modes))
            }
            category(screen, R.string.cat_camera) {
                switch(Prefs.CAMERA_STANDBY, R.string.pref_standby, true, R.string.pref_standby_sum)
                switch(Prefs.DEMO, R.string.pref_demo, false, R.string.pref_demo_sum)
                add(EditTextPreference(activity), Prefs.CAMERA_ID, R.string.pref_camera_id) {
                    it.setDefaultValue(Prefs.DEFAULT_CAMERA_ID)
                    it.editText.inputType = InputType.TYPE_CLASS_TEXT
                }
                add(ListPreference(activity), Prefs.RESOLUTION, R.string.pref_resolution) {
                    it.entries = Prefs.RESOLUTIONS
                    it.entryValues = Prefs.RESOLUTIONS
                    it.setDefaultValue(Prefs.RESOLUTIONS[0])
                }
                val quadrants = resources.getStringArray(R.array.quadrants)
                val labels = mapOf(
                    CameraId.FRONT to R.string.pref_quadrant_front, CameraId.REAR to R.string.pref_quadrant_rear,
                    CameraId.LEFT to R.string.pref_quadrant_left, CameraId.RIGHT to R.string.pref_quadrant_right,
                )
                for ((id, label) in labels) list(Prefs.quadrantKey(id), label, quadrants, id.ordinal)
                add(MultiSelectListPreference(activity), Prefs.MIRRORED, R.string.pref_mirrored) {
                    it.entries = arrayOf(R.string.nav_front, R.string.nav_rear, R.string.nav_left, R.string.nav_right).map(::getString).toTypedArray()
                    it.entryValues = CameraId.entries.map(CameraId::name).toTypedArray()
                }
            }
            showValues(screen)
        }

        private fun category(parent: PreferenceGroup, title: Int, fill: PreferenceCategory.() -> Unit) {
            val c = PreferenceCategory(activity)
            c.setTitle(title)
            parent.addPreference(c)
            c.fill()
        }

        private fun <T : Preference> PreferenceCategory.add(p: T, key: String?, title: Int, setup: (T) -> Unit = {}): T {
            p.key = key
            p.setTitle(title)
            if (p is android.preference.DialogPreference) p.setDialogTitle(title)
            setup(p)
            addPreference(p)
            return p
        }

        private fun PreferenceCategory.link(title: Int, summary: Int = 0, action: () -> Unit) = add(Preference(activity), null, title) {
            if (summary != 0) it.setSummary(summary)
            it.setOnPreferenceClickListener { action(); true }
        }

        private fun PreferenceCategory.switch(key: String, title: Int, default: Boolean, summary: Int = 0) =
            add(SwitchPreference(activity), key, title) {
                it.setDefaultValue(default)
                if (summary != 0) it.setSummary(summary)
            }

        /** Stores the index of the chosen entry. */
        private fun PreferenceCategory.list(key: String, title: Int, entries: Array<String>, default: Int = 0) =
            add(ListPreference(activity), key, title) {
                it.entries = entries
                it.entryValues = Array(entries.size) { i -> i.toString() }
                it.setDefaultValue(default.toString())
            }

        private fun PreferenceCategory.number(key: String, title: Int, default: Int, range: IntRange) =
            add(EditTextPreference(activity), key, title) {
                it.setDefaultValue(default.toString())
                it.editText.inputType = InputType.TYPE_CLASS_NUMBER
                it.setOnPreferenceChangeListener { _, value ->
                    val ok = (value as String).toIntOrNull() in range
                    if (!ok) toast(getString(R.string.number_invalid, range.first.toString(), range.last.toString()))
                    ok
                }
            }

        /** Stores what [clean] makes of the input, or nothing if that is null. */
        private fun PreferenceCategory.text(key: String, title: Int, hint: Int, flags: Int, clean: (String) -> String?) =
            add(EditTextPreference(activity), key, title) { p ->
                p.setDialogMessage(hint)
                p.editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or flags
                p.editText.isSingleLine = true
                p.setOnPreferenceChangeListener { _, value ->
                    clean(value as String)?.let { p.text = it }
                    false
                }
            }

        private operator fun IntRange.contains(v: Int?) = v != null && v >= first && v <= last

        private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

        /** Shows the current value under every entry that has one. */
        private fun showValues(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) when (val p = group.getPreference(i)) {
                is PreferenceGroup -> showValues(p)
                is ListPreference -> p.summary = p.entry
                is EditTextPreference -> p.summary = p.text.orEmpty().ifEmpty { "–" }
                is MultiSelectListPreference -> p.summary = p.entryValues.indices.filter { p.entryValues[it] in p.values }.joinToString { p.entries[it] }.ifEmpty { "–" }
            }
        }

        private fun linkCarPlay() {
            when (activity.app.navigation.carPlay.link(activity)) {
                CarPlayDirections.Link.LINKED, CarPlayDirections.Link.ASKING -> Unit
                CarPlayDirections.Link.NO_CARLINK -> toast(getString(R.string.navigation_no_carlink))
                CarPlayDirections.Link.NO_WIDGET -> toast(getString(R.string.navigation_no_widget))
                CarPlayDirections.Link.NO_CONSENT_SCREEN -> toast(getString(R.string.navigation_no_screen))
            }
            showNavigation()
        }

        private fun showNavigation() {
            val on = activity.app.prefs.navigationCard
            carPlay.isEnabled = on
            maps.isEnabled = on
            val link = activity.app.navigation.carPlay
            carPlay.setSummary(if (link.linked) R.string.navigation_ready else if (link.installed) R.string.navigation_connect else R.string.navigation_no_carlink)
            val installed = activity.packageManager.getLaunchIntentForPackage(MapsDirections.PACKAGE) != null
            maps.setSummary(if (!installed) R.string.navigation_no_maps else if (MapsListener.isAllowed(activity)) R.string.navigation_ready else R.string.navigation_allow)
        }

        private fun showOriginal() {
            original?.isChecked = OriginalApp.state(activity) == OriginalApp.State.OFF
        }

        override fun onResume() {
            super.onResume()
            showOriginal()
            activity.app.navigation.sync()
            activity.app.gps.sync()
            showNavigation()
            gps.setSummary(if (GpsSpeed.missing(activity) == null) R.string.pref_gps_ok else R.string.pref_gps_missing)
            overlay.setSummary(if (Settings.canDrawOverlays(activity)) R.string.pref_overlay_ok else R.string.pref_overlay_missing)
            preferenceManager.sharedPreferences.registerOnSharedPreferenceChangeListener(this)
        }

        override fun onPause() {
            preferenceManager.sharedPreferences.unregisterOnSharedPreferenceChangeListener(this)
            super.onPause()
        }

        override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
            showValues(preferenceScreen)
            val app = activity.app
            when {
                key == Prefs.SERVICE -> {
                    AvmService.sync(activity)
                    app.camera.prepare()
                }
                key == Prefs.CAMERA_STANDBY -> {
                    // Measure anew what this camera needs.
                    app.prefs.cameraFlow = false
                    app.camera.prepare()
                }
                key == Prefs.DEMO || key == Prefs.CAMERA_ID || key == Prefs.RESOLUTION -> app.camera.prepare()
                key == Prefs.NAVIGATION_CARD -> {
                    app.navigation.sync()
                    showNavigation()
                }
                key == Prefs.GPIO -> app.signals.reopenInputLines()
                key != null && key.startsWith("quadrant_") && !app.prefs.gridChoice.valid -> toast(getString(R.string.quadrant_invalid))
            }
            app.display.policy.settings = app.prefs.triggers()
            app.gps.sync()
        }
    }
}
