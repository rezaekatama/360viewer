package com.viewer360.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import com.viewer360.core.CarPlayState
import com.viewer360.core.Turn
import com.viewer360.core.TurnMemory

/**
 * CarPlay's directions, read from the navigation widget that CarLink (and DiPlay, its CarPlay engine) offers to launchers.
 * The widget itself never gets on screen. It is listened to all the time and not only while the surround view is up:
 * CarLink forgets a turn after half a minute at a standstill, so asking later is often too late. Main thread only.
 */
class CarPlayDirections(private val app: App, private val onChange: () -> Unit) {
    enum class Link { LINKED, ASKING, NO_CARLINK, NO_WIDGET, NO_CONSENT_SCREEN }

    var turn: Turn? = null
        private set
    var state = CarPlayState.SILENT
        private set

    private val prefs get() = app.prefs.raw

    // Null on firmware without widget support.
    private val manager: AppWidgetManager? = runCatching { AppWidgetManager.getInstance(app) }.getOrNull()
    private val host = Host(app)
    private val handler = Handler(Looper.getMainLooper())
    private val memory = TurnMemory()
    private var widget: Widget? = null
    private var on = false
    private var watching = false
    private var watchedSince = 0L

    /** What comes in is from the system's memory. */
    private var catchingUp = false

    /** Something came in while listening, not from the system's memory. */
    private var confirmed = false
    private var updatedAt = 0L
    private var said: Said? = null
    private var lookedAt = 0L
    private var asking = false
    private var renewed = false

    /** Connecting without asking was tried since the surround view came up; no need to bother Android more often. */
    private var tried = false

    val linked get() = widget != null || shared
    val report get() = "${if (shared) "asked directly" else if (widget != null) "widget" else "not connected"}, ${state.name.lowercase()}"

    fun turnOn() {
        if (!on) {
            on = true
            listen()
        }
        refresh()
    }

    fun turnOff() {
        if (!on) return
        on = false
        handler.removeCallbacks(check)
        handler.removeCallbacks(expire)
        share(false)
        runCatching { host.stopListening() }
        widget = null
        said = null
        state = CarPlayState.SILENT
        memory.forget()
        tick.run()
    }

    /** While the surround view is on screen, a silent widget is asked now and then. */
    fun watch(visible: Boolean) {
        watching = visible
        handler.removeCallbacks(check)
        if (!visible) return
        renewed = false
        tried = false
        watchedSince = System.currentTimeMillis()
        // Not right now: the camera picture comes first.
        handler.postDelayed(check, FIRST_CHECK_MS)
    }

    // ---- what is shown

    private val expire = Runnable {
        state = CarPlayState.SILENT
        // A picture that was never confirmed may be days old.
        if (confirmed) memory.lost(CarPlayState.SILENT, System.currentTimeMillis()) else memory.forget()
        tick.run()
    }

    private var tickedAt = 0L

    /** Shows what is remembered; again every second while it is held, as the car goes on, also in the background. */
    private val tick: Runnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val now = System.currentTimeMillis()
            val speed = app.signals.state.speedKmh / 3.6
            // Many head units never tell the speed, and then it reads 0.
            if (speed > 0) memory.speedKnown = true
            if (tickedAt != 0L) memory.moved(speed * ((now - tickedAt) / 1000.0).coerceIn(0.0, 3.0))
            val t = memory.current(now)
            val held = t != null && t.heldSince != 0L
            tickedAt = if (held) now else 0L
            if (held) handler.postDelayed(this, 1_000)
            if (t != turn) {
                turn = t
                onChange()
            }
        }
    }

    private fun show(t: Turn?, fresh: Boolean) {
        handler.removeCallbacks(expire)
        val now = System.currentTimeMillis()
        if (t == null) {
            memory.lost(state, now)
        } else {
            memory.seen(t, now)
            confirmed = fresh
            // During a route the widget is redrawn every second, so silence means that CarLink is stuck or gone.
            handler.postDelayed(expire, if (fresh) 10_000 else 3_000)
        }
        tick.run()
    }

    // ---- the widget

    private fun carLink() = APPS.firstOrNull { runCatching { app.packageManager.getPackageInfo(it, 0) }.isSuccess }
    val installed get() = carLink() != null

    private fun provider(): AppWidgetProviderInfo? =
        if (installed) runCatching { manager?.installedProviders }.getOrNull()?.firstOrNull { it.provider.className == PROVIDER } else null

    private fun info(id: Int) = if (id == 0) null else runCatching { manager?.getAppWidgetInfo(id) }.getOrNull()

    /** Each time anew: Android drops a listener without a word, for one after the head unit has slept. */
    private fun listen() = catchUp { runCatching { host.startListening() }.onFailure { Log.w(TAG, "No widgets", it) } }

    /**
     * Nothing came in for a while: that is normal without a route, but also what a lost listener looks like. Making the
     * view anew fetches the picture that the system holds, listener or not.
     */
    private val check: Runnable = object : Runnable {
        override fun run() {
            if (!on || !watching) return
            val now = System.currentTimeMillis()
            if (!linked && !tried) {
                tried = true
                refresh()
            }
            if (now - updatedAt >= CHECK_MS) {
                if (shared) ask()
                if (widget != null) {
                    listen()
                    pull()
                    // Not at once: CarLink may only be slow.
                    if (!renewed && now - watchedSince >= 4_500 && (state == CarPlayState.SILENT || state == CarPlayState.NEVER_DRAWN)) renew()
                }
            }
            handler.postDelayed(this, CHECK_MS)
        }
    }

    /** Matches [widget] to what is really bound: consent may just have been given, or CarLink removed. */
    fun refresh() {
        if (!on) return
        var id = prefs.getInt(KEY, 0)
        if (id != 0 && info(id) == null && !asking) {
            unlink()
            id = 0
        }
        // The system version may do this without asking.
        if (id == 0) provider()?.let { p -> id = bind(p) ?: 0 }
        val info = info(id)
        share(id == 0 && shareable && app.checkSelfPermission(SHARE_PERMISSION) == PackageManager.PERMISSION_GRANTED)
        if (info != null && widget == null) {
            // CarLink draws every one there is, also those that were left behind.
            runCatching { host.appWidgetIds.filter { it != id }.forEach(host::deleteAppWidgetId) }
            pull()
        }
    }

    /** A new widget, if the driver does not have to be asked. */
    private fun bind(provider: AppWidgetProviderInfo): Int? {
        val m = manager ?: return null
        val id = runCatching { host.allocateAppWidgetId() }.getOrNull() ?: return null
        if (!runCatching { m.bindAppWidgetIdIfAllowed(id, provider.provider) }.getOrDefault(false)) {
            runCatching { host.deleteAppWidgetId(id) }
            return null
        }
        prefs.edit().putInt(KEY, id).apply()
        return id
    }

    /** CarLink draws the widget when it is asked to, and Android asks only for a new one: so it takes the place of the silent one. */
    private fun renew() {
        renewed = true
        val old = prefs.getInt(KEY, 0)
        bind(info(old) ?: return) ?: return
        runCatching { host.deleteAppWidgetId(old) }
        pull()
    }

    private fun pull() {
        val id = prefs.getInt(KEY, 0)
        val info = info(id) ?: return
        catchUp {
            runCatching { host.createView(app, id, info) as Widget }.onSuccess { widget = it }.onFailure { Log.w(TAG, "No widget", it) }
        }
    }

    /** Asks the driver where necessary; then [answered] has to be called from onActivityResult or after the permission. */
    fun link(activity: Activity): Link {
        if (!installed) return Link.NO_CARLINK
        refresh()
        if (linked) return Link.LINKED
        val provider = provider()?.provider
        if (provider == null) {
            if (!shareable) return Link.NO_WIDGET
            activity.requestPermissions(arrayOf(SHARE_PERMISSION), REQUEST)
            return Link.ASKING
        }
        val id = runCatching { host.allocateAppWidgetId() }.getOrNull() ?: return Link.NO_WIDGET
        prefs.edit().putInt(KEY, id).apply()
        asking = true
        return try {
            activity.startActivityForResult(
                Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider),
                REQUEST,
            )
            Link.ASKING
        } catch (e: ActivityNotFoundException) {
            answered()
            Link.NO_CONSENT_SCREEN
        }
    }

    fun answered() {
        asking = false
        refresh()
    }

    private fun unlink() {
        val id = prefs.getInt(KEY, 0)
        if (id != 0) runCatching { host.deleteAppWidgetId(id) }
        prefs.edit().remove(KEY).apply()
        widget = null
        said = null
        state = CarPlayState.SILENT
        handler.removeCallbacks(expire)
        memory.forget()
        tick.run()
    }

    /** Opens CarPlay, exactly as a tap on the widget would. */
    fun open(): Boolean = opener?.let(::send) ?: (widget?.clickTarget()?.performClick() == true)

    /** The system first repeats the last picture it kept, which may be from a session that has ended. */
    private inline fun catchUp(block: () -> Unit) {
        catchingUp = true
        block()
        catchingUp = false
    }

    private class Said(val state: CarPlayState, val turn: Turn?) {
        // Not the arrow: a new view may hold another copy of the same one.
        private val text = listOf(state, turn?.distance, turn?.road, turn?.eta)
        override fun equals(other: Any?) = other is Said && other.text == text
        override fun hashCode() = text.hashCode()
    }

    private inner class Host(context: Context) : AppWidgetHost(context, HOST_ID) {
        override fun onCreateView(context: Context, id: Int, info: AppWidgetProviderInfo?): AppWidgetHostView = Widget(context)
    }

    private inner class Widget(context: Context) : AppWidgetHostView(context) {
        override fun updateAppWidget(views: RemoteViews?) {
            super.updateAppWidget(views)
            if (!on) return
            val before = said
            // Just an empty view in the place of the one before.
            if (catchingUp && views == null && before != null) return
            val now = System.currentTimeMillis()
            val recent = now - lookedAt < 3 * CHECK_MS
            lookedAt = now
            val new = read(views != null)
            // Fetched and the same as before is no news, or a turn from an app that is gone would never go away.
            if (catchingUp && new == before) return
            said = new
            // Fetched and different: CarLink is alive, only the listener was not.
            val fresh = !catchingUp || before != null && recent
            if (fresh) updatedAt = now
            state = new.state
            show(new.turn, fresh)
        }

        private fun read(drawn: Boolean): Said {
            val parts = namedViews(this)
            fun text(name: String) = (parts[name] as? TextView)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString().orEmpty().trim()
            val distance = text("widget_distance")
            val state = when {
                !drawn -> CarPlayState.NEVER_DRAWN
                distance.isEmpty() -> CarPlayState.UNREADABLE
                else -> CarPlayState.of(distance)
            }
            val arrow = (parts["widget_arrow"] as? ImageView)?.drawable?.constantState
            return Said(state, if (state == CarPlayState.ROUTE) Turn(arrow, distance, text("widget_road"), text("widget_eta")) else null)
        }

        fun clickTarget() = namedViews(this)["widget_root"]?.takeIf { it.hasOnClickListeners() }
    }

    // ---- without the widget

    /** Newer versions of CarLink also tell the directions to an app that the driver allows it, where there are no widgets. */
    private val shareable get() = runCatching { app.packageManager.getPermissionInfo(SHARE_PERMISSION, 0) }.isSuccess
    private var shared = false
    private var opener: PendingIntent? = null

    private val shareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = heard(intent)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // there is no such flag before Android 13
    private fun share(listen: Boolean) {
        if (listen == shared) return
        shared = listen
        if (listen) {
            val filter = IntentFilter(SHARE_ACTION)
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(shareReceiver, filter, Context.RECEIVER_EXPORTED) else app.registerReceiver(shareReceiver, filter)
            ask()
        } else {
            runCatching { app.unregisterReceiver(shareReceiver) }
            opener = null
        }
    }

    private fun ask() = APPS.forEach { app.sendBroadcast(Intent(SHARE_ASK).setPackage(it)) }

    @Suppress("DEPRECATION") // the replacements need Android 13
    private fun heard(intent: Intent) {
        if (!shared) return
        // Any app could send this, but not with a way into CarLink.
        opener = intent.getParcelableExtra<PendingIntent>("open")?.takeIf { it.creatorPackage in APPS } ?: return
        updatedAt = System.currentTimeMillis()
        val connected = intent.getBooleanExtra("connected", false)
        val route = connected && intent.getBooleanExtra("route", false)
        state = if (route) CarPlayState.ROUTE else if (connected) CarPlayState.NO_TURNS else CarPlayState.NO_CARPLAY
        fun text(name: String) = intent.getStringExtra(name).orEmpty().trim()
        val arrow = runCatching { intent.getParcelableExtra<Icon>("arrow")?.loadDrawable(app)?.constantState }.getOrNull()
        show(if (route) Turn(arrow, text("distance"), text("road"), text("eta")) else null, true)
    }

    private fun send(open: PendingIntent) = runCatching {
        // From Android 14 on, an app has to say that the screen may come up on its account.
        val options = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
        } else null
        open.send(app, 0, null, null, null, null, options)
    }.isSuccess

    companion object {
        /** For the answers to [link]. */
        const val REQUEST = 360
        private const val FIRST_CHECK_MS = 1_500L
        private const val CHECK_MS = 5_000L
        private const val SHARE_PERMISSION = "com.carlink.app.permission.READ_NAVIGATION"
        private const val SHARE_ACTION = "com.carlink.app.action.NAVIGATION"
        private const val SHARE_ASK = "com.carlink.app.action.ASK_NAVIGATION"
        private val APPS = listOf("com.carlink.app", "com.shihab.diplay")
        private const val PROVIDER = "com.shilapi.xcertplay.NavigationWidget"
        private const val HOST_ID = 3600
        private const val KEY = "navigation_widget"
    }
}
