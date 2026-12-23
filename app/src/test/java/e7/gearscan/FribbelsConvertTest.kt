package e7.gearscan

import e7.gearscan.data.Box
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Converts a saved /getItems response for comparison with tools/gear_scan/decode_scan.py output:
 * E7_RAW=raw.json E7_OUT=out.json ./gradlew testDebugUnitTest. Skipped when E7_RAW is unset.
 */
class FribbelsConvertTest {
    @Test
    fun convertSavedResponse() {
        val raw = System.getenv("E7_RAW")
        assumeTrue(raw != null)
        val r = Fribbels.convert(JSONObject(File(raw!!).readText()))
        File(System.getenv("E7_OUT")!!).writeText(r.toBoxJson().toString())
    }

    private fun gear(id: Int, stat: String = "cri_dmg", base: Any = 0.13): JSONObject =
        JSONObject()
            .put("id", id)
            .put("code", "testn")
            .put("type", "neck")
            .put("g", 5)
            .put("level", 85)
            .put("f", "set_speed")
            .put("p", 99)
            .put("op", JSONArray().put(JSONArray().put(stat).put(base))
                .put(JSONArray().put("att_rate").put(0.07))
                .put(JSONArray().put("speed").put(4))
                .put(JSONArray().put("cri").put(0.05))
                .put(JSONArray().put("res").put(0.06))
                .put(JSONArray().put("speed").put(3)))

    private fun response(vararg items: JSONObject): JSONObject = JSONObject()
        .put("status", "SUCCESS")
        .put("data", JSONArray(items.toList()))
        .put("units", JSONArray().put(JSONArray().put(JSONObject()
            .put("id", 99).put("name", "Synthetic Hero").put("code", "c0000").put("g", 6).put("z", 6))))

    @Test
    fun missingPercentMainIsRecoveredUsingExistingBaseRule() {
        val input = gear(1)
        val r = Fribbels.convert(response(input))
        val item = r.items.getJSONObject(0)
        assertEquals(65.0, item.getJSONObject("main").getDouble("value"), 0.0001)
        assertEquals("CriticalHitDamagePercent", item.getJSONObject("main").getString("type"))
        assertTrue(item.getBoolean("e7gearRecoveredMain"))
        assertEquals(1, r.recoveredMain)
        assertEquals(0, r.unread.length())
        assertFalse(input.has("main"))
        val box = Box.parse(r.toBoxJson().toString())
        assertEquals(1, box.items.size)
        assertEquals(1, box.heroes.size)
        assertEquals(65.0, box.items.single().main15, 0.0001)
    }

    @Test
    fun invalidMainTextAndNullRecoverFlatAndPercent() {
        val a = gear(1, "att", 100).put("mainStatValue", "NaN")
        val b = gear(2).put("mainStatValue", JSONObject.NULL)
        val r = Fribbels.convert(response(a, b))
        assertEquals(500.0, r.items.getJSONObject(0).getJSONObject("main").getDouble("value"), 0.0001)
        assertEquals(65.0, r.items.getJSONObject(1).getJSONObject("main").getDouble("value"), 0.0001)
        assertEquals(2, r.recoveredMain)
        assertEquals(0, r.unread.length())
    }

    @Test
    fun validServerMainAndRollsAreUnchanged() {
        val g = gear(1).put("mainStatValue", 0.70)
        g.getJSONArray("op").put(JSONArray().put("speed").put(2).put("u"))
        g.getJSONArray("op").put(JSONArray().put("cri").put(0.01).put("c"))
        val r = Fribbels.convert(response(g))
        val item = r.items.getJSONObject(0)
        assertEquals(70.0, item.getJSONObject("main").getDouble("value"), 0.0001)
        assertEquals(0, r.recoveredMain)
        assertEquals(0, r.unread.length())
        assertFalse(r.toBoxJson().has("e7gearImport"))
        assertEquals("99", item.getString("ingameEquippedId"))
        val subs = item.getJSONArray("substats")
        val speed = (0 until subs.length()).map(subs::getJSONObject).single { it.getString("type") == "Speed" }
        assertEquals(9.0, speed.getDouble("value"), 0.0001)
        assertEquals(2, speed.getInt("rolls"))
        val crit = (0 until subs.length()).map(subs::getJSONObject).single { it.getString("type") == "CriticalHitChancePercent" }
        assertTrue(crit.getBoolean("modified"))
        assertEquals(1, crit.getInt("rolls"))
    }

    @Test
    fun malformedGearIsPreservedAndDoesNotAbortOtherItems() {
        val invalidBase = gear(1, base = "NaN")
        val invalidSub = gear(2).put("mainStatValue", 0.65)
        invalidSub.getJSONArray("op").put(JSONArray().put("speed").put("NaN"))
        val invalidSlot = gear(3).put("type", "unknown")
        val valid = gear(4).put("mainStatValue", 0.65)
        val r = Fribbels.convert(response(invalidBase, invalidSub, invalidSlot, valid))
        assertEquals(1, r.items.length())
        assertEquals(4, r.items.getJSONObject(0).getInt("id"))
        assertEquals(3, r.unread.length())
        assertEquals(1, r.unread.getJSONObject(0).getInt("id"))
        assertFalse(r.unread.getJSONObject(0).has("main"))
        val box = r.toBoxJson()
        assertEquals(3, box.getJSONObject("e7gearImport").getJSONArray("unread").length())
        assertEquals(1, Box.parse(box.toString()).items.size)
    }

    @Test
    fun noReadableItemIsNotPresentedAsACompleteInventory() {
        val r = Fribbels.convert(response(gear(1, base = "NaN")))
        assertEquals(0, r.items.length())
        assertEquals(1, r.unread.length())
        assertEquals(0, r.recoveredMain)
    }
    @Test
    fun diagnosticCountsExcludedRecordsWithoutRawPrivateValues() {
        val artifact = JSONObject().put("code", "a0001").put("p", 99).put("level", 16)
            .put("id", 123456789).put("token", "DO_NOT_EXPORT")
        val valid = gear(1).put("mainStatValue", 0.65)
        val r = Fribbels.convert(response(valid, artifact))
        val diag = r.toBoxJson().getJSONObject("e7gearDiagnostic")
        assertEquals(1, diag.getInt("excludedNoSet"))
        assertEquals(1, diag.getInt("imported"))
        val candidate = diag.getJSONArray("artifactCandidates").getJSONObject(0)
        assertEquals("a0001", candidate.getString("code"))
        assertEquals(16, candidate.getInt("level"))
        assertEquals("c0000", candidate.getString("ownerHeroCode"))
        assertFalse(candidate.has("id"))
        assertFalse(diag.toString().contains("123456789"))
        assertFalse(diag.toString().contains("DO_NOT_EXPORT"))
    }
    @Test
    fun efArtifactIsLinkedByOwnerAndSanitizedFieldsAreRetained() {
        val op = JSONArray().put(JSONArray().put("att").put(23)).put(JSONArray().put("max_hp").put(42))
            .put(JSONArray().put("secret").put(123456789))
        val artifact = JSONObject().put("code", "ef0001").put("p", 99).put("e", 1234).put("sk", 3).put("op", op).put("id", 123456789)
        val unknown = JSONObject().put("code", "xyz012").put("p", 99).put("op", op)
        val result = Fribbels.convert(response(gear(1).put("mainStatValue", 0.65), artifact, unknown))
        val box = Box.parse(result.toBoxJson().toString())
        assertEquals("ef0001", box.heroes.single().scannedArtifactCode)
        assertEquals(1, box.items.size)
        val d = result.diagnostic
        assertEquals(3, d.getInt("schema")); assertEquals(1, d.getInt("linkedArtifacts"))
        val a = d.getJSONArray("artifactCandidates").getJSONObject(0)
        assertEquals("ef0001", a.getString("code")); assertEquals(1234, a.getInt("e")); assertEquals(2, a.getJSONArray("op").length())
        assertEquals(1, d.getJSONArray("unclassifiedRecords").length())
        assertFalse(d.toString().contains("123456789")); assertFalse(a.has("p"))
    }

    @Test
    fun classArtifactLinksAndRetainsExplicitLevelAndBase() {
        val op = JSONArray().put(JSONArray().put("att").put(7)).put(JSONArray().put("max_hp").put(63))
        val a = JSONObject().put("code", "efh99").put("p", 99).put("level", 16).put("e", 29115).put("op", op)
        val r = Fribbels.convert(response(a))
        val h = Box.parse(r.toBoxJson().toString()).heroes.single()
        assertEquals("efh99", h.scannedArtifactCode)
        assertEquals(16, h.scannedArtifactLevel)
        assertEquals(7.0, h.scannedArtifactBase[0]!!, 0.001)
        assertEquals(63.0, h.scannedArtifactBase[1]!!, 0.001)
        assertEquals(29115, h.scannedArtifactExperience)
    }

    @Test
    fun ambiguousArtifactOwnerDoesNotGuess() {
        val a = JSONObject().put("code", "ef0001").put("p", 99)
        val b = JSONObject().put("code", "ef0002").put("p", 99)
        assertEquals(null, Box.parse(Fribbels.convert(response(a, b)).toBoxJson().toString()).heroes.single().scannedArtifactCode)
    }
}

