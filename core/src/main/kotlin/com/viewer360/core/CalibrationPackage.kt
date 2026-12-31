package com.viewer360.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Pictures of all four cameras together with what is known about them, to calculate the calibration elsewhere. */
class CalibrationPackage(
    val calibration: CalibrationData,
    val grid: GridLayout,
    /** Whether the car moved on from picture to picture, always forwards. Otherwise it stood still. */
    val driving: Boolean,
    /** Generated pictures instead of those of real cameras. */
    val demo: Boolean,
) {
    private fun toJson() = JSONObject().put("version", 1).put("driving", driving).put("demo", demo)
        .put("quadrants", JSONArray(grid.quadrants)).put("mirrored", JSONArray(grid.mirrored.map { it.name }))
        .put("calibration", JSONObject(calibration.toJson()))

    /** [pictures] are the encoded 2x2 pictures as the camera delivers them. */
    fun write(out: OutputStream, pictures: List<File>) {
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, content: (OutputStream) -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                content(zip)
                zip.closeEntry()
            }
            entry(INFO) { it.write(toJson().toString(1).toByteArray()) }
            if (calibration.calibrated) for ((name, bytes) in VendorConfig.write(calibration)) entry("$CONFIG/$name") { it.write(bytes) }
            pictures.forEachIndexed { i, file -> entry("%s/%02d.%s".format(java.util.Locale.ROOT, PICTURES, i, file.extension)) { o -> file.inputStream().use { it.copyTo(o) } } }
        }
    }

    companion object {
        private const val INFO = "info.json"
        private const val PICTURES = "gambar"

        /** The folder that the original app and its backups use. */
        const val CONFIG = "3603D"

        /**
         * Lies next to the files for the original app, which round to whole pixels and tables: what was calculated, exactly.
         * It names the calibration file it belongs to, because the original app may replace that one later.
         */
        const val EXACT = "360viewer.json"

        private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes) }.value

        /** The exact calibration, if [files] have one that still belongs to them. */
        fun exact(files: Map<String, ByteArray>): CalibrationData? {
            val vendor = files[VendorConfig.CALIBRATION] ?: return null
            return try {
                val o = JSONObject((files[EXACT] ?: return null).decodeToString())
                if (o.getLong("belongsTo") == checksum(vendor)) CalibrationData.fromJson(o.getJSONObject("calibration").toString()) else null
            } catch (e: JSONException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        /** The package and its encoded pictures in order. */
        fun read(input: InputStream): Pair<CalibrationPackage, List<ByteArray>> {
            var info: JSONObject? = null
            val pictures = java.util.TreeMap<String, ByteArray>()
            entries(input, 32 shl 20) { name -> name == INFO || name.startsWith("$PICTURES/") }.forEach { (name, bytes) ->
                if (name == INFO) info = JSONObject(bytes.decodeToString()) else pictures[name] = bytes
            }
            val o = info ?: throw IOException("Not a calibration package: $INFO is missing")
            try {
                val mirrored = o.getJSONArray("mirrored").let { a -> List(a.length()) { CameraId.valueOf(a.getString(it)) } }.toSet()
                val grid = GridLayout(o.getJSONArray("quadrants").let { a -> List(a.length()) { a.getInt(it) } }, mirrored)
                val calibration = CalibrationData.fromJson(o.getJSONObject("calibration").toString())
                return CalibrationPackage(calibration, grid, o.getBoolean("driving"), o.getBoolean("demo")) to pictures.values.toList()
            } catch (e: JSONException) {
                throw IOException("$INFO is damaged", e)
            }
        }

        /** A calculated calibration, ready for the import. */
        fun writeResult(out: OutputStream, data: CalibrationData) = ZipOutputStream(out).use { zip ->
            val files = VendorConfig.write(data)
            val exact = JSONObject().put("belongsTo", checksum(files.getValue(VendorConfig.CALIBRATION))).put("calibration", JSONObject(data.toJson()))
            for ((name, bytes) in files + (EXACT to exact.toString().toByteArray())) {
                zip.putNextEntry(ZipEntry("$CONFIG/$name"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }

        /** The configuration files in a zip file, whatever folder they are in. */
        fun readConfig(input: InputStream): Map<String, ByteArray> =
            entries(input, 16 shl 20) { it.substringAfterLast('/').let { n -> n in VendorConfig.FILES || n == EXACT } }.mapKeys { it.key.substringAfterLast('/') }

        private fun entries(input: InputStream, most: Int, wanted: (String) -> Boolean): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory || !wanted(e.name)) continue
                    if (out.size >= 200) throw IOException("Too many files")
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(65536)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        bytes.write(buffer, 0, n)
                        if (bytes.size() > most) throw IOException("${e.name} is too large")
                    }
                    out[e.name] = bytes.toByteArray()
                }
            }
            return out
        }
    }
}
