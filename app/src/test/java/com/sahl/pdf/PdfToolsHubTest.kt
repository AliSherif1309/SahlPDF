package com.sahl.pdf

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfToolsHubTest {

    @Test
    fun backupRoundTripPreservesAllPreferenceTypes() {
        val original = mapOf(
            SettingsActivity.PREFS to mapOf<String, Any?>(
                SettingsActivity.FLOW_MODE to 2,
                SettingsActivity.FIT_MODE to 1,
                SettingsActivity.TWO_PAGE to true,
                SettingsActivity.CROP_MARGINS to false,
                SettingsActivity.READING_THEME to 3,
                SettingsActivity.KEEP_SCREEN to true,
                SettingsActivity.VOLUME_KEYS_TURN to true,
                SettingsActivity.REFLOW_TEXT_SP to 19.5f,
                "custom_long_pref" to 9_876_543_210L,
                "custom_string_pref" to "emerald-mode",
                "custom_string_set" to setOf("alpha", "beta", "gamma"),
            ),
        )

        val json = PdfBackup.exportToJson(original, exportedAtMs = 1_700_000_000_000L)
        val root = JSONObject(json)
        assertEquals(PdfBackup.SCHEMA_VERSION, root.getInt("schemaVersion"))
        assertEquals(PdfBackup.APP_ID, root.getString("appId"))

        val parsed = PdfBackup.parseAndValidate(json)
        assertTrue("Expected Valid parse result, got $parsed", parsed is PdfBackup.ParseResult.Valid)
        val valid = parsed as PdfBackup.ParseResult.Valid
        assertEquals(11, valid.entryCount)

        val restored = valid.prefsByFile.getValue(SettingsActivity.PREFS)
        assertEquals(2, restored[SettingsActivity.FLOW_MODE])
        assertTrue(restored[SettingsActivity.FLOW_MODE] is Int)

        assertEquals(1, restored[SettingsActivity.FIT_MODE])
        assertTrue(restored[SettingsActivity.FIT_MODE] is Int)

        assertEquals(true, restored[SettingsActivity.TWO_PAGE])
        assertTrue(restored[SettingsActivity.TWO_PAGE] is Boolean)

        assertEquals(false, restored[SettingsActivity.CROP_MARGINS])
        assertTrue(restored[SettingsActivity.CROP_MARGINS] is Boolean)

        assertEquals(3, restored[SettingsActivity.READING_THEME])
        assertEquals(true, restored[SettingsActivity.KEEP_SCREEN])
        assertEquals(true, restored[SettingsActivity.VOLUME_KEYS_TURN])

        val reflow = restored[SettingsActivity.REFLOW_TEXT_SP]
        assertTrue(reflow is Float)
        assertEquals(19.5f, reflow as Float, 0.0001f)

        assertEquals(9_876_543_210L, restored["custom_long_pref"])
        assertTrue(restored["custom_long_pref"] is Long)

        assertEquals("emerald-mode", restored["custom_string_pref"])
        assertTrue(restored["custom_string_pref"] is String)

        val strSet = restored["custom_string_set"]
        assertTrue(strSet is Set<*>)
        assertEquals(setOf("alpha", "beta", "gamma"), strSet)
    }

    @Test
    fun backupExcludesVolatileAndDeviceBoundKeysAndFiles() {
        val input = mapOf(
            SettingsActivity.PREFS to mapOf<String, Any?>(
                SettingsActivity.FLOW_MODE to 1,
                SettingsActivity.TV_DEFAULTS_DONE to true,
                "last" to 1_700_000_000_000L,
                "last_update_check" to 1_700_000_000_000L,
                "sync_timestamp" to 123456L,
                "cached_count" to 42,
                "pdf_count" to 12,
                "cache_dir_size" to 999L,
                "recent_doc" to "content://com.android.providers.downloads.documents/document/77",
                "local_path" to "file:///storage/emulated/0/Download/book.pdf",
                "uri_set" to setOf("content://media/external/file/5", "safe"),
            ),
            "sahl_updates" to mapOf<String, Any?>("last" to 1_700_000_000_000L),
            "sahl_pdf_library" to mapOf<String, Any?>("books" to """[{"uri":"content://a/1"}]"""),
            "sahl_pdf_bookmarks" to mapOf<String, Any?>("abc123" to "[]"),
        )

        val json = PdfBackup.exportToJson(input)
        val parsed = PdfBackup.parseAndValidate(json) as PdfBackup.ParseResult.Valid

        assertEquals(1, parsed.entryCount)
        assertEquals(setOf(SettingsActivity.PREFS), parsed.prefsByFile.keys)
        val entries = parsed.prefsByFile.getValue(SettingsActivity.PREFS)
        assertEquals(mapOf(SettingsActivity.FLOW_MODE to 1), entries)
        assertFalse(entries.containsKey(SettingsActivity.TV_DEFAULTS_DONE))
        assertFalse(entries.containsKey("last"))
        assertFalse(entries.containsKey("recent_doc"))
        assertFalse(entries.containsKey("local_path"))
        assertFalse(entries.containsKey("uri_set"))
    }

    @Test
    fun importRejectsCorruptedWrongAppUnsupportedSchemaAndEmptyPayloadsWithoutMutation() {
        val existingPrefs = mutableMapOf<String, Any>(
            SettingsActivity.FLOW_MODE to 2,
            SettingsActivity.KEEP_SCREEN to false,
        )

        fun tryApply(json: String): PdfBackup.ParseResult {
            val res = PdfBackup.parseAndValidate(json)
            if (res is PdfBackup.ParseResult.Valid) {
                res.prefsByFile[SettingsActivity.PREFS]?.let { existingPrefs.putAll(it) }
            }
            return res
        }

        // 1. Blank input
        assertTrue(tryApply("   ") is PdfBackup.ParseResult.Invalid)
        // 2. Corrupted JSON
        assertTrue(tryApply("{not valid json") is PdfBackup.ParseResult.Invalid)
        // 3. Wrong appId
        val wrongApp = """{"schemaVersion":1,"appId":"com.sahl.other","prefs":{"sahl_pdf_prefs":{"flow_mode":{"type":"int","value":0}}}}"""
        assertTrue(tryApply(wrongApp) is PdfBackup.ParseResult.Invalid)
        // 4. Unsupported schemaVersion
        val futureSchema = """{"schemaVersion":2,"appId":"com.sahl.pdf","prefs":{"sahl_pdf_prefs":{"flow_mode":{"type":"int","value":0}}}}"""
        assertTrue(tryApply(futureSchema) is PdfBackup.ParseResult.Invalid)
        // 5. Missing prefs
        val missingPrefs = """{"schemaVersion":1,"appId":"com.sahl.pdf"}"""
        assertTrue(tryApply(missingPrefs) is PdfBackup.ParseResult.Invalid)
        // 6. Empty prefs payload
        val emptyPrefs = """{"schemaVersion":1,"appId":"com.sahl.pdf","prefs":{}}"""
        assertTrue(tryApply(emptyPrefs) is PdfBackup.ParseResult.Invalid)
        // 7. Only excluded/volatile keys -> empty after filtering
        val onlyVolatile = """{"schemaVersion":1,"appId":"com.sahl.pdf","prefs":{"sahl_pdf_prefs":{"tv_defaults_done":{"type":"boolean","value":true},"recent_doc":{"type":"string","value":"content://doc/1"}}}}"""
        assertTrue(tryApply(onlyVolatile) is PdfBackup.ParseResult.Invalid)
        // 8. Type mismatch inside entry
        val badType = """{"schemaVersion":1,"appId":"com.sahl.pdf","prefs":{"sahl_pdf_prefs":{"two_page":{"type":"boolean","value":"true"}}}}"""
        assertTrue(tryApply(badType) is PdfBackup.ParseResult.Invalid)

        // Existing preferences remain completely untouched
        assertEquals(2, existingPrefs[SettingsActivity.FLOW_MODE])
        assertEquals(false, existingPrefs[SettingsActivity.KEEP_SCREEN])
        assertEquals(2, existingPrefs.size)
    }

    @Test
    fun healthCheckEvaluatesApi30PlusGrantedAndOptional() {
        val granted = PdfHealthCheck.evaluate(
            PdfHealthCheck.HealthInputs(
                sdkInt = 34,
                isExternalStorageManager = true,
                hasReadExternalStorage = false,
                hasCameraPermission = true,
                hasMlKitScanner = true,
                hasWifiLan = true,
            ),
        )
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.allFilesStatus)
        assertEquals(PdfHealthCheck.ActionKind.NONE, granted.allFilesAction)
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.cameraStatus)
        assertEquals(PdfHealthCheck.ActionKind.NONE, granted.cameraAction)
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.scannerStatus)
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.wifiStatus)

        val optional = PdfHealthCheck.evaluate(
            PdfHealthCheck.HealthInputs(
                sdkInt = 30,
                isExternalStorageManager = false,
                hasReadExternalStorage = true, // ignored on API 30+
                hasCameraPermission = false,
                hasMlKitScanner = false,
                hasWifiLan = false,
            ),
        )
        assertEquals(PdfHealthCheck.StatusTone.OPTIONAL, optional.allFilesStatus)
        assertEquals(PdfHealthCheck.ActionKind.SETUP_ALL_FILES, optional.allFilesAction)
        assertEquals(PdfHealthCheck.StatusTone.OPTIONAL, optional.cameraStatus)
        assertEquals(PdfHealthCheck.ActionKind.REQUEST_CAMERA, optional.cameraAction)
        assertEquals(PdfHealthCheck.StatusTone.BUILT_IN, optional.scannerStatus)
        assertEquals(PdfHealthCheck.StatusTone.OFFLINE, optional.wifiStatus)
    }

    @Test
    fun healthCheckEvaluatesApi26To29GrantedAndOptional() {
        val granted = PdfHealthCheck.evaluate(
            PdfHealthCheck.HealthInputs(
                sdkInt = 29,
                isExternalStorageManager = false,
                hasReadExternalStorage = true,
                hasCameraPermission = true,
                hasMlKitScanner = false,
                hasWifiLan = true,
            ),
        )
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.allFilesStatus)
        assertEquals(PdfHealthCheck.ActionKind.NONE, granted.allFilesAction)
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.cameraStatus)
        assertEquals(PdfHealthCheck.StatusTone.BUILT_IN, granted.scannerStatus)
        assertEquals(PdfHealthCheck.StatusTone.READY, granted.wifiStatus)

        val optional = PdfHealthCheck.evaluate(
            PdfHealthCheck.HealthInputs(
                sdkInt = 26,
                isExternalStorageManager = true, // ignored on API 26-29
                hasReadExternalStorage = false,
                hasCameraPermission = false,
                hasMlKitScanner = true,
                hasWifiLan = false,
            ),
        )
        assertEquals(PdfHealthCheck.StatusTone.OPTIONAL, optional.allFilesStatus)
        assertEquals(PdfHealthCheck.ActionKind.REQUEST_STORAGE, optional.allFilesAction)
        assertEquals(PdfHealthCheck.StatusTone.OPTIONAL, optional.cameraStatus)
        assertEquals(PdfHealthCheck.ActionKind.REQUEST_CAMERA, optional.cameraAction)
        assertEquals(PdfHealthCheck.StatusTone.READY, optional.scannerStatus)
        assertEquals(PdfHealthCheck.StatusTone.OFFLINE, optional.wifiStatus)
    }
}
