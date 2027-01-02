package com.viewer360.app

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.viewer360.core.MapsText
import com.viewer360.core.Turn

/** Android gives the notifications to this service if the driver allows it. Only those of Google Maps are looked at. */
class MapsListener : NotificationListenerService() {
    override fun onListenerConnected() {
        running = this
        app.navigation.sync()
    }

    override fun onListenerDisconnected() = end()

    override fun onDestroy() {
        end()
        super.onDestroy()
    }

    private fun end() {
        if (running === this) running = null
        app.navigation.maps.stop()
    }

    override fun onNotificationPosted(n: StatusBarNotification?) {
        if (n != null && app.prefs.navigationCard) app.navigation.maps.posted(n)
    }

    override fun onNotificationRemoved(n: StatusBarNotification?) {
        if (n != null) app.navigation.maps.removed(n)
    }

    companion object {
        var running: MapsListener? = null
            private set

        private fun name(context: Context) = ComponentName(context, MapsListener::class.java)

        fun isAllowed(context: Context) = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it) == name(context) }

        /** Android can forget to bring the service back after an update of the app. */
        fun revive(context: Context) {
            if (running == null && isAllowed(context)) runCatching { requestRebind(name(context)) }
        }
    }
}

/**
 * The directions of Google Maps on the head unit itself, from its notification. That goes away with the route, so nothing
 * here has to expire. Main thread only.
 */
class MapsDirections(private val context: Context, private val onChange: () -> Unit) {
    var turn: Turn? = null
        private set

    /** What became of the last notification, for the diagnostics; never what it said. */
    var report = "no notification yet"
        private set

    private var key: String? = null
    private var arrow: Bitmap? = null
    private var arrowState: Drawable.ConstantState? = null

    /** [all]: every notification there is now. */
    fun start(all: List<StatusBarNotification>) {
        if (all.none { it.key == key }) stop()
        all.forEach(::posted)
    }

    fun stop() {
        key = null
        show(null)
    }

    fun removed(n: StatusBarNotification) {
        if (n.key == key) stop()
    }

    fun posted(n: StatusBarNotification) {
        if (n.packageName != PACKAGE || !n.isOngoing && n.notification.category != "navigation") return
        val extras = n.notification.extras
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)
        var sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
        var icon = n.notification.getLargeIcon()?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
        if (title.isNullOrBlank()) {
            // Older versions drew the notification themselves.
            val views = drawn(n.notification)
            fun said(vararg names: String) = names.firstNotNullOfOrNull { (views[it] as? TextView)?.text?.takeIf(CharSequence::isNotBlank) }
            title = said("nav_title", "lockscreen_directions", "title")
            text = said("nav_description", "lockscreen_eta", "text")
            sub = said("nav_time", "header_text")
            icon = icon ?: listOf("nav_notification_icon", "right_icon", "lockscreen_notification_icon")
                .firstNotNullOfOrNull { (views[it] as? ImageView)?.drawable }
        }
        val read = MapsText.read(title, text, sub)
        report = if (read != null) "notification read" else "notification not understood"
        // No distance and no trip in the one that guided until now: "Rerouting", or the driver has arrived.
        val shown = read ?: if (n.key == key) MapsText("", MapsText.tidy(title), "") else return
        key = n.key
        show(Turn(arrow(icon), shown.distance, shown.road, shown.eta))
    }

    private fun show(t: Turn?) {
        if (t == turn) return
        turn = t
        onChange()
    }

    @Suppress("DEPRECATION") // this is how those versions did it
    private fun drawn(n: Notification): Map<String, View> {
        val views = n.bigContentView ?: n.contentView ?: return emptyMap()
        return runCatching { namedViews(views.apply(context, FrameLayout(context))) }.getOrDefault(emptyMap())
    }

    /** The same object for the same arrow, as it comes anew with every notification. */
    private fun arrow(icon: Drawable?): Drawable.ConstantState? {
        if (icon == null) return null
        val new = Bitmap.createBitmap(ARROW, ARROW, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, ARROW, ARROW)
        icon.draw(Canvas(new))
        whiten(new)
        if (arrow?.sameAs(new) != true) {
            arrow = new
            arrowState = BitmapDrawable(context.resources, new).constantState
        }
        return arrowState
    }

    /** A dark arrow without a ground of its own would be lost on the card. */
    private fun whiten(b: Bitmap) {
        val p = IntArray(ARROW * ARROW)
        b.getPixels(p, 0, ARROW, 0, 0, ARROW, ARROW)
        var solid = 0
        var light = 0L
        for (c in p) if (c ushr 24 > 127) {
            solid++
            light += ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8
        }
        if (solid == 0 || solid * 2 > p.size || light / solid > 160) return
        for (i in p.indices) p[i] = p[i] or 0xFFFFFF
        b.setPixels(p, 0, ARROW, 0, 0, ARROW, ARROW)
    }

    companion object {
        const val PACKAGE = "com.google.android.apps.maps"
        private const val ARROW = 128
    }
}

/** A view and all that is in it, by the names in the layout of the app that made it. */
internal fun namedViews(root: View): Map<String, View> = HashMap<String, View>().also { found ->
    fun visit(v: View) {
        if (v.id != View.NO_ID) runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()?.let { found[it] = v }
        if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
    }
    visit(root)
}
