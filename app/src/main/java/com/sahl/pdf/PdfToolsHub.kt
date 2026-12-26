package com.sahl.pdf

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Pure JSON backup/restore helpers for Sahl PDF user settings (SAF, zero extra permissions).
 * Preserves exact SharedPreferences types and excludes volatile/device-bound keys.
 */
object PdfBackup {
    const val SCHEMA_VERSION = 1
    const val APP_ID = "com.sahl.pdf"
    const val DEFAULT_FILE_NAME = "sahl-pdf-backup.json"
    private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

    val ALLOWED_PREF_FILES: Set<String> = setOf(SettingsActivity.PREFS)

    val EXCLUDED_PREF_FILES: Set<String> = setOf(
        "sahl_updates",
        "sahl_pdf_library",
        "sahl_pdf_bookmarks",
        "sahl_pdf_notes",
        "sahl_pdf_inks",
        "sahl_pdf_shapes",
        "sahl_pdf_sig_placements",
    )

    val EXCLUDED_KEYS: Set<String> = setOf(
        SettingsActivity.TV_DEFAULTS_DONE,
        "last",
        "last_update_check",
        "books",
        "recent_books",
        "cached_count",
    )

    sealed class ParseResult {
        data class Valid(
            val prefsByFile: Map<String, Map<String, Any>>,
            val entryCount: Int,
        ) : ParseResult()

        data class Invalid(val reason: String) : ParseResult()
    }

    /** Returns true if a key or value is volatile, cached, or device-bound (e.g. content:// URIs). */
    fun isVolatileOrDeviceBoundKey(key: String, value: Any? = null): Boolean {
        if (key.isBlank() || key in EXCLUDED_KEYS) return true
        val lower = key.lowercase()
        if (lower.startsWith("last_check") ||
            lower.endsWith("_timestamp") ||
            lower.endsWith("_ts") ||
            lower.startsWith("cache_") ||
            lower.endsWith("_cache") ||
            lower.endsWith("_count") ||
            lower.endsWith("_uri") ||
            lower.contains("recent_uri")
        ) {
            return true
        }
        if (value is String && isDeviceBoundUri(value)) return true
        if (value is Set<*> && value.any { it is String && isDeviceBoundUri(it) }) return true
        return false
    }

    private fun isDeviceBoundUri(s: String): Boolean {
        val trimmed = s.trim()
        return trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("file://", ignoreCase = true)
    }

    /** Serializes preference maps into a versioned JSON backup string with exact value types. */
    fun exportToJson(
        prefsByFile: Map<String, Map<String, Any?>>,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val prefsRoot = JSONObject()
        for ((fileName, entries) in prefsByFile) {
            if (fileName.isBlank() || fileName in EXCLUDED_PREF_FILES) continue
            val fileObj = JSONObject()
            for ((key, rawVal) in entries) {
                if (rawVal == null || isVolatileOrDeviceBoundKey(key, rawVal)) continue
                val encoded = encodeValue(rawVal) ?: continue
                fileObj.put(key, encoded)
            }
            if (fileObj.length() > 0) {
                prefsRoot.put(fileName, fileObj)
            }
        }
        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("appId", APP_ID)
            put("exportedAt", exportedAtMs)
            put("prefs", prefsRoot)
        }.toString(2)
    }

    private fun encodeValue(value: Any): JSONObject? {
        return when (value) {
            is Boolean -> JSONObject().put("type", "boolean").put("value", value)
            is Int -> JSONObject().put("type", "int").put("value", value)
            is Long -> JSONObject().put("type", "long").put("value", value)
            is Float -> {
                if (!value.isFinite()) null
                else JSONObject().put("type", "float").put("value", value.toDouble())
            }
            is String -> JSONObject().put("type", "string").put("value", value)
            is Set<*> -> {
                val arr = JSONArray()
                for (item in value) {
                    if (item !is String) return null
                    arr.put(item)
                }
                JSONObject().put("type", "string_set").put("value", arr)
            }
            else -> null
        }
    }

    /** Strictly validates and parses a backup JSON payload without mutating any state. */
    fun parseAndValidate(json: String): ParseResult {
        if (json.isBlank()) return ParseResult.Invalid("empty_input")
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return ParseResult.Invalid("malformed_json")
        }

        val appId = root.opt("appId") as? String
        if (appId != APP_ID) return ParseResult.Invalid("wrong_app_id")

        val versionRaw = root.opt("schemaVersion")
        val version = when (versionRaw) {
            is Int -> versionRaw
            is Long -> if (versionRaw in Int.MIN_VALUE..Int.MAX_VALUE) versionRaw.toInt() else -1
            else -> -1
        }
        if (version != SCHEMA_VERSION) return ParseResult.Invalid("unsupported_schema_version")

        val prefsObj = root.optJSONObject("prefs") ?: return ParseResult.Invalid("missing_prefs")

        val parsedFiles = LinkedHashMap<String, Map<String, Any>>()
        var totalEntries = 0

        val fileKeys = prefsObj.keys()
        while (fileKeys.hasNext()) {
            val fileName = fileKeys.next()
            if (fileName.isBlank() || fileName in EXCLUDED_PREF_FILES) continue
            val fileObj = prefsObj.optJSONObject(fileName)
                ?: return ParseResult.Invalid("invalid_pref_file:$fileName")

            val parsedEntries = LinkedHashMap<String, Any>()
            val entryKeys = fileObj.keys()
            while (entryKeys.hasNext()) {
                val key = entryKeys.next()
                val entryObj = fileObj.optJSONObject(key)
                    ?: return ParseResult.Invalid("invalid_entry:$key")
                val decoded = decodeValue(entryObj)
                    ?: return ParseResult.Invalid("invalid_value:$key")
                if (isVolatileOrDeviceBoundKey(key, decoded)) continue
                parsedEntries[key] = decoded
                totalEntries++
            }
            if (parsedEntries.isNotEmpty()) {
                parsedFiles[fileName] = parsedEntries
            }
        }

        if (totalEntries == 0) return ParseResult.Invalid("empty_payload")
        return ParseResult.Valid(parsedFiles, totalEntries)
    }

    private fun decodeValue(entryObj: JSONObject): Any? {
        val type = entryObj.opt("type") as? String ?: return null
        if (!entryObj.has("value") || entryObj.isNull("value")) return null
        val raw = entryObj.get("value")
        return when (type) {
            "boolean" -> raw as? Boolean
            "int" -> when (raw) {
                is Int -> raw
                is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
                is Number -> {
                    val d = raw.toDouble()
                    if (d.isFinite() && d == d.toLong().toDouble() && d.toLong() in Int.MIN_VALUE..Int.MAX_VALUE) {
                        d.toInt()
                    } else {
                        null
                    }
                }
                else -> null
            }
            "long" -> when (raw) {
                is Long -> raw
                is Int -> raw.toLong()
                is Number -> {
                    val d = raw.toDouble()
                    if (d.isFinite() && d == d.toLong().toDouble()) d.toLong() else null
                }
                else -> null
            }
            "float" -> {
                if (raw !is Number) return null
                val f = raw.toDouble().toFloat()
                if (f.isFinite()) f else null
            }
            "string" -> raw as? String
            "string_set" -> {
                val arr = raw as? JSONArray ?: return null
                val out = LinkedHashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i) as? String ?: return null
                    out.add(item)
                }
                out
            }
            else -> null
        }
    }

    /** Exports Sahl PDF stable user preferences (including active defaults) to JSON. */
    fun exportFromContext(context: Context): String {
        val sp = context.getSharedPreferences(SettingsActivity.PREFS, Context.MODE_PRIVATE)
        val merged = LinkedHashMap<String, Any?>()
        val nightLegacy = sp.getBoolean(SettingsActivity.NIGHT, false)
        merged[SettingsActivity.FLOW_MODE] = sp.getInt(SettingsActivity.FLOW_MODE, 0)
        merged[SettingsActivity.FIT_MODE] = sp.getInt(SettingsActivity.FIT_MODE, 0)
        merged[SettingsActivity.TWO_PAGE] = sp.getBoolean(SettingsActivity.TWO_PAGE, false)
        merged[SettingsActivity.CROP_MARGINS] = sp.getBoolean(SettingsActivity.CROP_MARGINS, false)
        merged[SettingsActivity.READING_THEME] = sp.getInt(
            SettingsActivity.READING_THEME,
            if (nightLegacy) 1 else 0,
        )
        merged[SettingsActivity.NIGHT] = nightLegacy
        merged[SettingsActivity.KEEP_SCREEN] = sp.getBoolean(SettingsActivity.KEEP_SCREEN, true)
        merged[SettingsActivity.VOLUME_KEYS_TURN] = sp.getBoolean(SettingsActivity.VOLUME_KEYS_TURN, false)
        merged[SettingsActivity.REFLOW_TEXT_SP] = sp.getFloat(SettingsActivity.REFLOW_TEXT_SP, 17f)
        for ((k, v) in sp.all) {
            if (!merged.containsKey(k)) {
                merged[k] = v
            }
        }
        return exportToJson(mapOf(SettingsActivity.PREFS to merged))
    }

    /** Applies a validated backup payload to allowed Sahl PDF SharedPreferences without clearing existing keys. */
    fun applyToContext(context: Context, valid: ParseResult.Valid): Int {
        var restored = 0
        for ((fileName, entries) in valid.prefsByFile) {
            if (fileName !in ALLOWED_PREF_FILES) continue
            val sp = context.getSharedPreferences(fileName, Context.MODE_PRIVATE)
            val editor = sp.edit()
            var fileCount = 0
            for ((key, value) in entries) {
                if (isVolatileOrDeviceBoundKey(key, value)) continue
                when (value) {
                    is Boolean -> {
                        editor.putBoolean(key, value)
                        fileCount++
                    }
                    is Int -> {
                        editor.putInt(key, value)
                        fileCount++
                    }
                    is Long -> {
                        editor.putLong(key, value)
                        fileCount++
                    }
                    is Float -> {
                        editor.putFloat(key, value)
                        fileCount++
                    }
                    is String -> {
                        editor.putString(key, value)
                        fileCount++
                    }
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        val strSet = value.filterIsInstance<String>().toSet()
                        editor.putStringSet(key, strSet)
                        fileCount++
                    }
                }
            }
            if (fileCount > 0) {
                editor.commit()
                restored += fileCount
            }
        }
        return restored
    }

    /** Writes backup JSON to a SAF document URI. Call off the main thread. */
    fun writeToUri(context: Context, uri: Uri, json: String): Boolean = try {
        val os = context.contentResolver.openOutputStream(uri, "wt")
            ?: context.contentResolver.openOutputStream(uri)
            ?: return false
        os.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        true
    } catch (_: Exception) {
        false
    }

    /** Reads backup JSON from a SAF document URI with a safe size cap. Call off the main thread. */
    fun readFromUri(context: Context, uri: Uri): String? = try {
        val ins = context.contentResolver.openInputStream(uri) ?: return null
        ins.use { src ->
            val buf = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_IMPORT_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Setup & Permissions Health Check for Sahl PDF.
 * Checks only permissions/capabilities declared and used in AndroidManifest.xml.
 */
object PdfHealthCheck {

    enum class StatusTone { READY, OPTIONAL, BUILT_IN, OFFLINE }

    enum class ActionKind { NONE, SETUP_ALL_FILES, REQUEST_STORAGE, REQUEST_CAMERA }

    data class HealthInputs(
        val sdkInt: Int,
        val isExternalStorageManager: Boolean,
        val hasReadExternalStorage: Boolean,
        val hasCameraPermission: Boolean,
        val hasMlKitScanner: Boolean,
        val hasWifiLan: Boolean,
    )

    data class HealthEvaluation(
        val allFilesStatus: StatusTone,
        val allFilesAction: ActionKind,
        val cameraStatus: StatusTone,
        val cameraAction: ActionKind,
        val scannerStatus: StatusTone,
        val wifiStatus: StatusTone,
    )

    /** Pure JVM evaluation of permission and capability readiness across API 26–29 vs API 30+. */
    fun evaluate(inputs: HealthInputs): HealthEvaluation {
        val (allFilesStatus, allFilesAction) = if (inputs.sdkInt >= 30) {
            if (inputs.isExternalStorageManager) {
                StatusTone.READY to ActionKind.NONE
            } else {
                StatusTone.OPTIONAL to ActionKind.SETUP_ALL_FILES
            }
        } else {
            if (inputs.hasReadExternalStorage) {
                StatusTone.READY to ActionKind.NONE
            } else {
                StatusTone.OPTIONAL to ActionKind.REQUEST_STORAGE
            }
        }

        val (cameraStatus, cameraAction) = if (inputs.hasCameraPermission) {
            StatusTone.READY to ActionKind.NONE
        } else {
            StatusTone.OPTIONAL to ActionKind.REQUEST_CAMERA
        }

        val scannerStatus = if (inputs.hasMlKitScanner) StatusTone.READY else StatusTone.BUILT_IN
        val wifiStatus = if (inputs.hasWifiLan) StatusTone.READY else StatusTone.OFFLINE

        return HealthEvaluation(
            allFilesStatus = allFilesStatus,
            allFilesAction = allFilesAction,
            cameraStatus = cameraStatus,
            cameraAction = cameraAction,
            scannerStatus = scannerStatus,
            wifiStatus = wifiStatus,
        )
    }

    /** Collects live device readiness using only declared permissions (read-only). */
    fun inspectDevice(context: Context): HealthInputs {
        val sdk = Build.VERSION.SDK_INT
        val allFiles = if (sdk >= 30) Environment.isExternalStorageManager() else false
        val readStorage = context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        val camera = context.checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val mlKit = isMlKitScannerAvailable(context)
        val wifiLan = hasLocalWifiLan()
        return HealthInputs(
            sdkInt = sdk,
            isExternalStorageManager = allFiles,
            hasReadExternalStorage = readStorage,
            hasCameraPermission = camera,
            hasMlKitScanner = mlKit,
            hasWifiLan = wifiLan,
        )
    }

    private fun isMlKitScannerAvailable(context: Context): Boolean = try {
        val cls = Class.forName("com.google.android.gms.common.GoogleApiAvailability")
        val instance = cls.getMethod("getInstance").invoke(null)
        val status = cls.getMethod("isGooglePlayServicesAvailable", Context::class.java)
            .invoke(instance, context) as? Int
        status == 0
    } catch (_: Throwable) {
        false
    }

    /** Read-only local LAN/Wi-Fi check matching WifiTransfer without requiring ACCESS_NETWORK_STATE. */
    private fun hasLocalWifiLan(): Boolean = try {
        val ifaces = NetworkInterface.getNetworkInterfaces()
        var found = false
        while (ifaces != null && ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val name = iface.name?.lowercase().orEmpty()
            if (name.startsWith("rmnet") ||
                name.startsWith("ccmni") ||
                name.startsWith("pdp") ||
                name.startsWith("tun") ||
                name.startsWith("ppp")
            ) {
                continue
            }
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    found = true
                    break
                }
            }
            if (found) break
        }
        found
    } catch (_: Throwable) {
        false
    }

    fun openAllFilesSettings(activity: Activity) {
        val pkgUri = Uri.parse("package:${activity.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
        )
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }

    fun openAppDetailsSettings(activity: Activity) {
        try {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")),
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Shows the Setup & Permissions bottom sheet and returns a refresh callback so
     * SettingsActivity can re-evaluate immediately in onResume() without background polling.
     */
    fun showSheet(
        activity: Activity,
        onRequestStorage: () -> Unit,
        onRequestCamera: () -> Unit,
        onDismiss: () -> Unit,
    ): () -> Unit {
        val pal = Palette(activity)
        fun dp(v: Number) = Ui.dp(activity, v)

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }

        var dlgRef: Dialog? = null

        fun actionPill(label: String, click: () -> Unit): TextView = TextView(activity).apply {
            text = label
            setTextColor(pal.onAccent)
            textSize = 12.5f
            isSingleLine = true
            maxLines = 1
            ellipsize = null
            gravity = Gravity.CENTER
            SahlUi.applyFont(this, bold = true)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            Ui.focusable(this, pal.accent, dp(16).toFloat(), pal.gold)
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(6)
            }
        }

        fun statusBadge(tone: StatusTone): TextView {
            val (labelRes, bg, fg, stroke) = when (tone) {
                StatusTone.READY -> Quad(R.string.status_ready, pal.accentSoft, pal.accent, pal.accent)
                StatusTone.OPTIONAL -> Quad(R.string.status_optional, pal.surfaceAlt, pal.sub, pal.divider)
                StatusTone.BUILT_IN -> Quad(R.string.status_builtin, pal.surfaceAlt, pal.sub, pal.divider)
                StatusTone.OFFLINE -> Quad(R.string.status_offline, pal.surfaceAlt, pal.sub, pal.divider)
            }
            return SahlUi.statusPill(activity, activity.getString(labelRes), bg, fg, stroke)
        }

        fun buildRow(
            title: String,
            desc: String,
            tone: StatusTone,
            actionLabel: String? = null,
            onAction: (() -> Unit)? = null,
        ): View {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(12), dp(4), dp(12))
            }

            val leftCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            leftCol.addView(TextView(activity).apply {
                text = title
                textSize = 15f
                setTextColor(pal.text)
                SahlUi.applyFont(this, bold = true)
            })
            leftCol.addView(TextView(activity).apply {
                text = desc
                textSize = 12.5f
                setTextColor(pal.sub)
                SahlUi.applyFont(this)
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(
                leftCol,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12)
                },
            )

            val rightCol = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
            }
            rightCol.addView(statusBadge(tone))
            if (actionLabel != null && onAction != null) {
                rightCol.addView(actionPill(actionLabel, onAction))
            }
            row.addView(
                rightCol,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            return row
        }

        fun divider() = View(activity).apply {
            setBackgroundColor(pal.divider)
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        }

        fun populate() {
            container.removeAllViews()
            val eval = evaluate(inspectDevice(activity))

            val allFilesActionLabel = when (eval.allFilesAction) {
                ActionKind.SETUP_ALL_FILES -> activity.getString(R.string.action_setup)
                ActionKind.REQUEST_STORAGE -> activity.getString(R.string.action_fix)
                else -> null
            }
            val allFilesAction: (() -> Unit)? = when (eval.allFilesAction) {
                ActionKind.SETUP_ALL_FILES -> ({ openAllFilesSettings(activity) })
                ActionKind.REQUEST_STORAGE -> onRequestStorage
                else -> null
            }

            container.addView(
                buildRow(
                    title = activity.getString(R.string.health_all_files_title),
                    desc = activity.getString(R.string.health_all_files_desc),
                    tone = eval.allFilesStatus,
                    actionLabel = allFilesActionLabel,
                    onAction = allFilesAction,
                ),
            )
            container.addView(divider())

            val cameraActionLabel = if (eval.cameraAction == ActionKind.REQUEST_CAMERA) {
                activity.getString(R.string.action_fix)
            } else {
                null
            }
            val cameraAction: (() -> Unit)? = if (eval.cameraAction == ActionKind.REQUEST_CAMERA) {
                onRequestCamera
            } else {
                null
            }
            container.addView(
                buildRow(
                    title = activity.getString(R.string.health_camera_title),
                    desc = activity.getString(R.string.health_camera_desc),
                    tone = eval.cameraStatus,
                    actionLabel = cameraActionLabel,
                    onAction = cameraAction,
                ),
            )
            container.addView(divider())

            val scannerDesc = if (eval.scannerStatus == StatusTone.READY) {
                activity.getString(R.string.health_scanner_desc_mlkit)
            } else {
                activity.getString(R.string.health_scanner_desc_builtin)
            }
            container.addView(
                buildRow(
                    title = activity.getString(R.string.health_scanner_title),
                    desc = scannerDesc,
                    tone = eval.scannerStatus,
                ),
            )
            container.addView(divider())

            val wifiDesc = if (eval.wifiStatus == StatusTone.READY) {
                activity.getString(R.string.health_wifi_desc_ready)
            } else {
                activity.getString(R.string.health_wifi_desc_offline)
            }
            container.addView(
                buildRow(
                    title = activity.getString(R.string.health_wifi_title),
                    desc = wifiDesc,
                    tone = eval.wifiStatus,
                ),
            )
        }

        populate()
        dlgRef = SahlUi.sahlBottomSheet(
            activity = activity,
            title = activity.getString(R.string.setup_permissions),
            content = container,
            wrapInScroll = true,
            onDismiss = onDismiss,
        )

        return {
            if (!activity.isFinishing && dlgRef?.isShowing == true) {
                populate()
            }
        }
    }

    private data class Quad(val labelRes: Int, val bg: Int, val fg: Int, val stroke: Int)
}
