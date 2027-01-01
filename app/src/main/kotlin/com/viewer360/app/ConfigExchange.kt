package com.viewer360.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.viewer360.core.CalibrationPackage
import com.viewer360.core.CameraId
import com.viewer360.core.VendorConfig
import com.viewer360.core.VendorConfigException
import com.viewer360.core.VendorSettings
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Somewhere the original app's files are or go. */
interface ConfigFolder {
    val name: String

    /** Null if there is no such file. */
    fun read(file: String): ByteArray?
    fun write(file: String, content: ByteArray)
}

/** Lens tables take a few megabytes at most; do not let a wrong file fill the memory. */
private fun InputStream.readLimited(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(65536)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        if (out.size() > 16 shl 20) throw IOException("File is too large")
    }
}

class PlainFolder(private val dir: File) : ConfigFolder {
    override val name: String get() = dir.path

    override fun read(file: String) = File(dir, file).takeIf { it.isFile }?.inputStream()?.use { it.readLimited() }

    override fun write(file: String, content: ByteArray) {
        val target = File(dir, file)
        // Complete the new file first, so that a full disk does not cost the old one.
        val fresh = File(dir, "$file.new")
        fresh.writeBytes(content)
        if (!fresh.renameTo(target)) {
            fresh.delete()
            throw IOException("Cannot replace $target")
        }
    }
}

/** A folder picked in the system's file chooser, typically on a USB drive. */
class PickedFolder(private val resolver: ContentResolver, private val tree: Uri) : ConfigFolder {
    private val root = DocumentsContract.getTreeDocumentId(tree)
    override val name: String get() = root.substringAfter(':').ifEmpty { root }

    /** [file] may lie in a folder below this one. */
    private fun find(file: String): Uri? = file.split('/').fold(root as String?) { parent, name -> parent?.let { child(it, name) } }
        ?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it) }

    private fun child(parent: String, name: String): String? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) return c.getString(0)
        }
        return null
    }

    override fun read(file: String) = find(file)?.let { uri -> resolver.openInputStream(uri)?.use { it.readLimited() } }

    override fun write(file: String, content: ByteArray) {
        val uri = find(file)
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, root), "application/octet-stream", file)
            ?: throw IOException("Cannot create $file")
        (resolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write $file")).use { it.write(content) }
    }
}

/** The name people know a picked file by; its address may only hold a number. */
fun ContentResolver.fileName(uri: Uri): String {
    val name = try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: RuntimeException) {
        // Whatever goes wrong in another app's file provider; the file itself may be fine.
        null
    }
    return name ?: uri.lastPathSegment ?: uri.toString()
}

/** The configuration files out of a zip file, such as the result calculated from a calibration package. */
class ZipFolder(resolver: ContentResolver, uri: Uri) : ConfigFolder {
    private val files = (resolver.openInputStream(uri) ?: throw IOException("Cannot read $uri")).use(CalibrationPackage::readConfig)
    override val name = resolver.fileName(uri)
    override fun read(file: String) = files[file]
    override fun write(file: String, content: ByteArray) = throw IOException("Read only")
}

/** What the original app, if it is installed on this device, lets us see. That takes the "system" flavor. */
object OriginalApp {
    const val PACKAGE = VendorSettings.PACKAGE

    enum class State { ABSENT, ON, OFF }

    private fun info(context: Context) = try {
        context.packageManager.getApplicationInfo(PACKAGE, 0)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    fun state(context: Context) = when (info(context)?.enabled) {
        null -> State.ABSENT
        true -> State.ON
        false -> State.OFF
    }

    /** Android lets apps with the same user id turn each other on and off. */
    fun canSwitch(context: Context) = info(context)?.uid == Process.myUid()

    /**
     * Turned off, it neither opens on vehicle signals nor uses the camera, but its files stay for the import.
     * "Disabled by the user" is the state that the system settings offer to undo.
     */
    fun switch(context: Context, on: Boolean) {
        context.app.prefs.replacing = !on
        apply(context, on)
    }

    private fun apply(context: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        context.packageManager.setApplicationEnabledSetting(PACKAGE, state, 0)
        context.app.signals.reopenInputLines()
        context.app.camera.prepare()
    }

    /**
     * Some head units turn their own apps on again at every start. What the user has decided holds nevertheless. To be
     * called once per process; this process may well be a new one because of that very change, see [InputLines].
     */
    fun keepReplaced(app: App) {
        if (!canSwitch(app)) return
        if (app.prefs.replacing == null && state(app) == State.OFF) app.prefs.replacing = true
        val main = Handler(Looper.getMainLooper())
        val check = Runnable { replaceAgain(app) }
        app.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.data?.schemeSpecificPart != PACKAGE) return
                    main.removeCallbacks(check)
                    main.postDelayed(check, SETTLE_MS)
                }
            },
            IntentFilter(Intent.ACTION_PACKAGE_CHANGED).apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addDataScheme("package")
            },
        )
        main.post(check)
    }

    private fun replaceAgain(app: App) {
        if (app.prefs.replacing != true || !canSwitch(app) || state(app) != State.ON) return
        val now = SystemClock.elapsedRealtime()
        val start = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0).toLong()
        val times = app.prefs.replacedAt.takeIf { it.firstOrNull() == start }.orEmpty().drop(1).filter { it > now - FIGHT_MS }
        if (times.size >= FIGHT_TIMES) {
            // Something insists. Taking turns forever would only keep the head unit busy.
            Log.w(TAG, "The original app keeps being turned on")
            return
        }
        app.prefs.replacedAt = listOf(start) + times + now
        Log.i(TAG, "The original app was on again")
        apply(app, on = false)
    }

    private const val SETTLE_MS = 300L
    private const val FIGHT_MS = 300_000L
    private const val FIGHT_TIMES = 8

    /** Asks first, then turns the original app off. */
    fun offerReplacing(activity: Activity, done: () -> Unit = {}) {
        val text = activity.getString(R.string.replace_text) +
            if (activity.app.signals.readsInputLines) "" else "\n\n" + activity.getString(R.string.replace_no_lines)
        AlertDialog.Builder(activity).setTitle(R.string.replace_title).setMessage(text)
            .setPositiveButton(R.string.replace_yes) { _, _ ->
                switch(activity, on = false)
                done()
                val signals = activity.app.signals
                AlertDialog.Builder(activity)
                    .setMessage(if (signals.readsInputLines) R.string.replace_done else R.string.replace_done_no_lines)
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            .setNegativeButton(R.string.replace_no, null).show()
    }

    /** Says everything beforehand: Android may end this process along with the change, see [InputLines]. */
    fun offerRestoring(activity: Activity, done: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(R.string.restore_title).setMessage(R.string.restore_text)
            .setPositiveButton(R.string.restore_yes) { _, _ ->
                switch(activity, on = true)
                done()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Null if the settings are out of reach. */
    fun settings(context: Context): VendorSettings? = try {
        val other = context.createPackageContext(PACKAGE, 0)
        // Without access the preferences would just look empty.
        if (!File(other.dataDir, "shared_prefs/${VendorSettings.PREFERENCES}.xml").canRead()) null
        else VendorSettings.of(other.getSharedPreferences(VendorSettings.PREFERENCES, Context.MODE_PRIVATE).all)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "The original app's settings are not accessible", e)
        null
    }

    val hasCalibration get() = File(VendorConfig.FOLDER, VendorConfig.CALIBRATION).canRead()
}

/** Import from and export to the config folder of the original 360 app. */
class ConfigExchange(private val activity: Activity, private val onImported: () -> Unit = {}) {
    private val app get() = activity.app
    private var exporting = false

    /** Lets the user say where; [onActivityResult] continues when that involves the file chooser. */
    fun start(export: Boolean) {
        exporting = export
        val own = activity.getExternalFilesDir("3603D")
        val places = ArrayList<Pair<String, () -> Unit>>()
        val original = File(VendorConfig.FOLDER)
        if (export && original.canWrite()) {
            places += activity.getString(R.string.exchange_original, original.path) to { run(PlainFolder(original)) }
        }
        if (!export && (OriginalApp.hasCalibration || OriginalApp.settings(activity) != null)) {
            places += activity.getString(R.string.import_installed) to ::importInstalled
        }
        if (!export) places += activity.getString(R.string.import_zip) to ::pickZip
        places += activity.getString(R.string.exchange_pick) to ::pick
        // Reachable with adb even where the head unit has no file chooser.
        if (own != null) places += activity.getString(R.string.exchange_own, own.path) to { run(PlainFolder(own)) }
        AlertDialog.Builder(activity).setTitle(if (export) R.string.export_title else R.string.import_title)
            .setItems(places.map { it.first }.toTypedArray()) { _, i -> places[i].second() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun pick() = choose(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), if (exporting) REQUEST_EXPORT else REQUEST_IMPORT)

    // Not only "application/zip": what a file from a USB drive is reported as differs.
    private fun pickZip() = choose(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_ZIP)

    private fun choose(what: Intent, request: Int) {
        try {
            @Suppress("DEPRECATION") // the replacement needs AndroidX
            activity.startActivityForResult(what, request)
        } catch (e: ActivityNotFoundException) {
            message(activity.getString(R.string.exchange_no_chooser))
        }
    }

    fun onActivityResult(request: Int, result: Int, intent: Intent?) {
        if (request != REQUEST_EXPORT && request != REQUEST_IMPORT && request != REQUEST_ZIP) return
        val tree = intent?.data
        if (result != Activity.RESULT_OK || tree == null) return
        if (request == REQUEST_ZIP) {
            import { ZipFolder(activity.contentResolver, tree) }
            return
        }
        exporting = request == REQUEST_EXPORT
        run(PickedFolder(activity.contentResolver, tree))
    }

    private fun run(folder: ConfigFolder) = if (exporting) export(folder) else import { folder }

    /** Reads or writes in the background, then shows what came of it. */
    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        Toast.makeText(activity, R.string.exchange_busy, Toast.LENGTH_SHORT).show()
        Thread({
            val result = runCatching(work)
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                result.onSuccess(done).onFailure { e ->
                    if (e !is VendorConfigException && e !is IOException && e !is SecurityException && e !is IllegalArgumentException) throw e
                    Log.w(TAG, "Config exchange failed", e)
                    message(activity.getString(R.string.exchange_failed, e.message ?: e.javaClass.simpleName))
                }
            }
        }, "config-exchange").start()
    }

    /** Everything the original app has on this head unit: calibration, lens tables and settings. */
    fun importInstalled() {
        val folder = PlainFolder(File(VendorConfig.FOLDER))
        if (OriginalApp.hasCalibration) import(OriginalApp.settings(activity)) { folder } else OriginalApp.settings(activity)?.let(::confirmSettings)
    }

    private fun import(settings: VendorSettings? = null, open: () -> ConfigFolder) = background({
        val folder = open()
        val files = (VendorConfig.FILES + CalibrationPackage.EXACT).mapNotNull { f -> folder.read(f)?.let { f to it } }.toMap()
        if (VendorConfig.CALIBRATION !in files) throw IOException(activity.getString(R.string.import_none, folder.name))
        val exact = CalibrationPackage.exact(files)
        Triple(folder.name, exact, if (exact != null) null else VendorConfig.read(files) { path -> lensTable(folder, path) })
    }) { (name, exact, found) ->
        if (found == null) {
            val calculated = exact ?: return@background
            confirm(activity.getString(R.string.import_exact, name)) { app.prefs.calibration = app.prefs.sizedForModel(calculated) }
            return@background
        }
        val names = mapOf(
            CameraId.FRONT to R.string.nav_front, CameraId.REAR to R.string.nav_rear, CameraId.LEFT to R.string.nav_left, CameraId.RIGHT to R.string.nav_right,
        )
        val text = buildString {
            append(activity.getString(R.string.import_found, name)).append("\n\n")
            for ((id, rms) in found.rmsPixels) append("${activity.getString(names.getValue(id))}: ${activity.getString(R.string.import_px, rms.coerceAtMost(999.0))}\n")
            append("\n").append(activity.getString(if (found.lensKnown) R.string.import_lens else R.string.import_no_lens))
            if (found.rmsPixels.values.any { it > VendorConfig.POOR_PIXELS }) append("\n").append(activity.getString(R.string.import_poor))
            if (app.prefs.drawsAyla) append("\n\n").append(activity.getString(R.string.import_ayla))
            if (settings != null) append("\n\n").append(activity.getString(R.string.import_settings))
        }
        confirm(text) {
            app.prefs.calibration = app.prefs.sizedForModel(found.data)
            found.view?.let(app.prefs::adopt)
            settings?.let(app.prefs::adopt)
        }
    }

    private fun confirmSettings(settings: VendorSettings) =
        confirm(activity.getString(R.string.import_only_settings)) { app.prefs.adopt(settings) }

    private fun confirm(text: String, use: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(R.string.import_title).setMessage(text)
            .setPositiveButton(R.string.import_use) { _, _ ->
                use()
                Toast.makeText(activity, R.string.import_done, Toast.LENGTH_SHORT).show()
                onImported()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** A table named in the calibration: from the imported folder if it came along, else from this head unit. */
    private fun lensTable(folder: ConfigFolder, path: String): ByteArray? {
        if (path.startsWith("/")) return readable(File(path))
        return folder.read(path) ?: readable(File(VendorConfig.SYSTEM_FOLDER, path)) ?: readable(File(VendorConfig.FOLDER, path))
    }

    private fun readable(file: File) = if (file.canRead()) PlainFolder(file.parentFile!!).read(file.name) else null

    private fun export(folder: ConfigFolder) {
        val data = app.prefs.calibration
        if (!data.calibrated) {
            message(activity.getString(R.string.export_nothing))
            return
        }
        background({
            val existing = VendorConfig.FILES.mapNotNull { f -> folder.read(f)?.let { f to it } }.toMap()
            val files = VendorConfig.write(data, existing, app.prefs::describe)
            // Keep what was there before the very first export; later ones would only back up our own files.
            if (folder.read(VendorConfig.CALIBRATION + BACKUP) == null) for ((name, content) in existing) folder.write(name + BACKUP, content)
            for ((name, content) in files) folder.write(name, content)
        }) { message(activity.getString(R.string.export_done, folder.name)) }
    }

    private fun message(text: String) {
        AlertDialog.Builder(activity).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    private companion object {
        const val REQUEST_IMPORT = 71
        const val REQUEST_EXPORT = 72
        const val REQUEST_ZIP = 73
        const val BACKUP = ".bak"
    }
}
