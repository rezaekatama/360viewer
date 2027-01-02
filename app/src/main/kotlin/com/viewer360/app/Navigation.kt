package com.viewer360.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.viewer360.core.Turn
import com.viewer360.core.chooseTurn

/** The next turn of whichever navigation app is guiding. Main thread only. */
class Navigation(private val app: App) {
    val maps = MapsDirections(app, ::pick)
    val carPlay = CarPlayDirections(app, ::pick)
    var turn: Turn? = null
        private set
    private var fromMaps = false
    var onChange: (() -> Unit)? = null

    /** Starts or stops reading, as the settings have it. */
    fun sync() {
        if (!app.prefs.navigationCard) {
            carPlay.turnOff()
            maps.stop()
            return
        }
        carPlay.turnOn()
        val listener = MapsListener.running
        if (listener == null) MapsListener.revive(app)
        // Looked at anew each time, in case Android has missed to tell of one.
        else runCatching { maps.start(listener.activeNotifications.orEmpty().toList()) }
    }

    private fun pick() {
        app.gps.sync()
        val m = maps.turn
        val next = chooseTurn(carPlay.turn, m)
        fromMaps = next != null && next === m
        if (next == turn) return
        turn = next
        onChange?.invoke()
    }

    /** Brings up the app that is guiding. */
    fun open(context: Context): Boolean {
        if (!fromMaps) return carPlay.open()
        val intent = context.packageManager.getLaunchIntentForPackage(MapsDirections.PACKAGE) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    val report get() = if (!app.prefs.navigationCard) "off" else
        "CarPlay ${carPlay.report}; Maps ${if (MapsListener.running == null) "no access" else maps.report}"
}

/** Arrow, distance, road and arrival in a corner of the picture. */
@SuppressLint("ViewConstructor") // never in a layout file
class TurnCard(context: Context) : LinearLayout(context) {
    private val arrow = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val distance = line(26f, 1).apply { paint.isFakeBoldText = true }
    private val road = line(16f, 1)
    private val eta = line(13f, 1).apply { alpha = 0.8f }
    private var shown: Turn? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.turn_card)
        setPadding(dp(10), dp(6), dp(12), dp(6))
        addView(arrow, LayoutParams(dp(56), dp(56)))
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(distance)
            addView(road)
            addView(eta)
        }
        addView(texts, LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
        visibility = View.GONE
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun line(size: Float, lines: Int) = TextView(context).apply {
        setTextColor(0xFFFFFFFF.toInt())
        textSize = size
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    fun show(t: Turn?) {
        if (t == shown) return
        shown = t
        visibility = if (t == null) View.GONE else View.VISIBLE
        if (t == null) return
        arrow.setImageDrawable((t.arrow as? Drawable.ConstantState)?.newDrawable(resources) ?: context.getDrawable(R.drawable.ic_turn))
        distance.text = t.distance
        distance.visibility = if (t.distance.isEmpty()) View.GONE else View.VISIBLE
        road.maxLines = if (t.distance.isEmpty()) 3 else 1
        road.text = t.road
        road.visibility = if (t.road.isEmpty()) View.GONE else View.VISIBLE
        eta.text = t.eta
        eta.visibility = if (t.eta.isEmpty()) View.GONE else View.VISIBLE
        // Dimmed while CarLink no longer confirms it.
        alpha = if (t.heldSince != 0L) 0.75f else 1f
        contentDescription = listOf(t.distance, t.road, t.eta).filter { it.isNotEmpty() }.joinToString(", ")
    }
}
