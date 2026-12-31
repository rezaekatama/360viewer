package com.viewer360.app

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.viewer360.core.CarDimensions
import com.viewer360.core.MatLayout

private class Field(val label: Int, val metres: Double, val range: IntRange)

/** Asks for the car's measurements in centimetres, and for those of the mats unless [mats] is null. */
internal fun Activity.measurementsDialog(car: CarDimensions, mats: MatLayout?, done: (CarDimensions, MatLayout?) -> Unit) {
    val fields = arrayListOf(
        Field(R.string.m_length, car.length, 200..900), Field(R.string.m_width, car.width, 120..280),
        Field(R.string.m_height, car.height, 100..350), Field(R.string.m_wheelbase, car.wheelbase, 150..600),
        Field(R.string.m_overhang, car.rearOverhang, 20..250), Field(R.string.m_mirror, car.mirrorFromFront, 50..350),
        Field(R.string.m_front_height, car.frontCameraHeight, 20..200), Field(R.string.m_rear_height, car.rearCameraHeight, 20..320),
        Field(R.string.m_side_height, car.sideCameraHeight, 50..250),
    )
    if (mats != null) {
        fields += Field(R.string.m_mat_size, mats.size, 20..200)
        fields += Field(R.string.m_mat_front, mats.frontGap, 0..300)
        fields += Field(R.string.m_mat_rear, mats.rearGap, 0..300)
        fields += Field(R.string.m_mat_side, mats.sideGap, 0..200)
    }
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
    }
    val inputs = fields.map { f ->
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { setText(f.label) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            contentDescription = getString(f.label)
            setText(Math.round(f.metres * 100).toString())
        }
        row.addView(input, dp(90), WRAP_CONTENT)
        list.addView(row)
        input
    }
    val dialog = AlertDialog.Builder(this).setTitle(R.string.calib_measure)
        .setView(ScrollView(this).apply { addView(list) })
        .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null)
        .setNeutralButton(R.string.m_ayla, null).show()
    // The body only: how high the cameras sit depends on the installation.
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        val a = CarDimensions.AYLA
        listOf(a.length, a.width, a.height, a.wheelbase, a.rearOverhang, a.mirrorFromFront).forEachIndexed { i, v ->
            inputs[i].setText(Math.round(v * 100).toString())
            inputs[i].error = null
        }
    }
    // Set separately so that a wrong number keeps the dialog open.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        var valid = true
        val v = fields.indices.map { i ->
            val n = inputs[i].text.toString().toIntOrNull()
            val r = fields[i].range
            if (n == null || n !in r) {
                inputs[i].error = getString(R.string.number_invalid, r.first.toString(), r.last.toString())
                valid = false
            }
            (n ?: 0) / 100.0
        }
        if (valid) {
            done(CarDimensions(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]), mats?.let { MatLayout(v[9], v[10], v[11], v[12]) })
            dialog.dismiss()
        }
    }
}
