package e7.gearscan

import java.io.IOException
import java.net.HttpURLConnection
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Decoding happens on Fribbels' server, exactly as in the Fribbels optimizer's auto-importer
 * (app/js/lib/scanner.js); convert/convertItem mirror its finishedReading/convertItems.
 */
object Fribbels {
    const val API = "https://krivpfvxi0.execute-api.us-west-2.amazonaws.com/dev/getItems"

    class Result(
        val items: JSONArray,
        val heroes: JSONArray,
        val unread: JSONArray,
        val recoveredMain: Int,
        val diagnostic: JSONObject = JSONObject(),
    ) {
        fun toBoxJson(): JSONObject = JSONObject().put("items", items).put("heroes", heroes).apply {
            put("e7gearDiagnostic", diagnostic)
            if (unread.length() > 0 || recoveredMain > 0) {
                put("e7gearImport", JSONObject().put("unread", unread).put("recoveredMain", recoveredMain))
            }
        }
    }

    fun getItems(http: e7.gearscan.data.Http, segments: List<String>): JSONObject {
        val c = http.open(API) as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 180000
        c.doOutput = true
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.bufferedWriter().use { w ->
            w.write("{\"data\":[")
            segments.forEachIndexed { i, s ->
                if (i > 0) w.write(",")
                w.write("\"$s\"")
            }
            w.write("]}")
        }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code != 200) throw IOException("Fribbels API HTTP $code: ${body.take(300)}")
        return JSONObject(body)
    }

    fun convert(resp: JSONObject): Result {
        if (resp.optString("status") != "SUCCESS")
            throw JSONException("Fribbels API status ${resp.optString("status")}")
        val items = JSONArray()
        val unread = JSONArray()
        var recoveredMain = 0
        resp.optJSONArray("data")?.objects()
            ?.filter { it.has("f") && !it.isNull("f") && it.opt("f") != "" }
            ?.forEach { raw ->
                // Keep the original gear record intact if an individual conversion fails.
                val item = JSONObject(raw.toString())
                val readable = try {
                    convertItem(item)
                } catch (_: JSONException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
                if (readable) {
                    items.put(item)
                    if (item.optBoolean("e7gearRecoveredMain")) recoveredMain++
                } else {
                    unread.put(raw)
                }
            }

        val units = resp.optJSONArray("units")?.let { lists ->
            (0 until lists.length()).map { lists.getJSONArray(it) }.maxByOrNull { it.length() }
        } ?: JSONArray()
        val heroes = JSONArray()
        units.objects().filter { it.optString("name").isNotEmpty() }.forEach { u ->
            if (u.has("id")) {
                u.put("stars", if (u.has("g")) u.get("g") else JSONObject.NULL)
                u.put("awaken", if (u.has("z")) u.get("z") else JSONObject.NULL)
            }
            heroes.put(u)
        }
        // The server includes non-set records such as artifacts. Match only a single
        // recognized artifact-shaped code per exact owner ID; the catalogue checks identity later.
        val equipped = nonSetRecords(resp).filter { artifactCode(it.optString("code")) && it.optString("p").isNotEmpty() }
            .groupBy { it.optString("p") }
        heroes.objects().forEach { h ->
            h.remove("e7gearArtifactCode")
            h.remove("e7gearArtifact")
            equipped[h.optString("id")]?.singleOrNull()?.let { a ->
                val code = a.optString("code")
                h.put("e7gearArtifactCode", code)
                // Keep only the fields needed to identify and calculate the equipped artifact.
                val art = JSONObject().put("code", code)
                for (key in listOf("level", "lv", "enhance", "e", "exp", "g", "sk")) {
                    val n = a.optDouble(key)
                    if (n.isFinite() && n >= 0.0 && n <= 10000000.0) art.put(key, n)
                }
                val op = JSONArray()
                a.optJSONArray("op")?.let { raw ->
                    for (i in 0 until min(raw.length(), 20)) {
                        val pair = raw.optJSONArray(i) ?: continue
                        val stat = pair.optString(0)
                        val value = pair.optDouble(1)
                        if (stat in setOf("att", "max_hp", "def") && value.isFinite() && value in 0.0..1000000.0)
                            op.put(JSONArray().put(stat).put(value))
                    }
                }
                art.put("op", op)
                h.put("e7gearArtifact", art)
            }
        }
        return Result(items, heroes, unread, recoveredMain, diagnostic(resp, heroes, items.length(), unread.length()))
    }

    private fun artifactCode(code: String): Boolean = code.matches(Regex("(?:ef[a-z]?|a)[0-9]{2,6}"))

    private fun nonSetRecords(resp: JSONObject): List<JSONObject> =
        (resp.optJSONArray("data")?.objects().orEmpty().filter { !it.has("f") || it.isNull("f") || it.opt("f") == "" } +
            resp.optJSONArray("artifacts")?.objects().orEmpty())

    /** Local, deliberately restricted diagnostic. No capture, account ID, raw record or arbitrary string value. */
    private fun diagnostic(resp: JSONObject, heroes: JSONArray, imported: Int, unread: Int): JSONObject {
        fun keys(o: JSONObject): List<String> = o.keys().asSequence().filter { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,35}")) }.sorted().toList()
        fun records(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        val data = records(resp.optJSONArray("data"))
        val excluded = data.filter { !it.has("f") || it.isNull("f") || it.opt("f") == "" }
        val shapes = JSONObject()
        excluded.groupingBy { keys(it).joinToString(",") }.eachCount().entries.sortedByDescending { it.value }.take(30)
            .forEach { shapes.put(it.key, it.value) }
        val counts = JSONObject()
        keys(resp).forEach { k -> resp.optJSONArray(k)?.let { counts.put(k, it.length()) } }
        val ownerCodes = records(heroes).associate { it.optString("id") to it.optString("code") }
        val candidates = JSONArray()
        val unclassified = JSONObject()
        val unclassifiedRecords = JSONArray()
        val allowedStat = setOf("att", "max_hp", "def", "speed", "att_rate", "max_hp_rate", "def_rate", "cri", "cri_dmg", "acc", "res", "coop")
        val nonSet = nonSetRecords(resp)
        nonSet.take(2000).forEach { r ->
            val code = r.optString("code")
            if (code.matches(Regex("[a-zA-Z][a-zA-Z0-9_]{1,23}"))) {
                val c = JSONObject().put("code", code)
                ownerCodes[r.optString("p")]?.takeIf { it.matches(Regex("c[0-9]{3,6}")) }?.let { c.put("ownerHeroCode", it) }
                // Only bounded, named numeric level/exp fields. Keep their source names; do not infer a level from exp.
                listOf("level", "lv", "enhance", "e", "exp", "g", "mg", "sk").forEach { k ->
                    val n = r.optDouble(k)
                    if (n.isFinite() && n >= 0.0 && n <= 10000000.0) c.put(k, n)
                }
                val op = JSONArray()
                r.optJSONArray("op")?.let { raw ->
                    for (i in 0 until min(raw.length(), 20)) {
                        val pair = raw.optJSONArray(i) ?: continue
                        val stat = pair.optString(0)
                        val value = pair.optDouble(1)
                        if (stat in allowedStat && value.isFinite() && value in 0.0..1000000.0)
                            op.put(JSONArray().put(stat).put(value))
                    }
                }
                if (op.length() > 0) c.put("op", op)
                if (artifactCode(code)) candidates.put(c) else {
                    unclassified.put(code, unclassified.optInt(code) + 1)
                    unclassifiedRecords.put(c)
                }
            }
        }
        return JSONObject().put("schema", 3).put("arrayCounts", counts)
            .put("gearRecords", data.size - excluded.size).put("imported", imported).put("unread", unread)
            .put("excludedNoSet", excluded.size).put("excludedShapes", shapes).put("artifactCandidates", candidates)
            .put("unclassifiedCodeCounts", unclassified).put("unclassifiedRecords", unclassifiedRecords)
            .put("linkedArtifacts", records(heroes).count { it.has("e7gearArtifactCode") })
    }

    private val STAT = mapOf(
        "att_rate" to "AttackPercent", "max_hp_rate" to "HealthPercent", "def_rate" to "DefensePercent",
        "att" to "Attack", "max_hp" to "Health", "def" to "Defense", "speed" to "Speed",
        "res" to "EffectResistancePercent", "cri" to "CriticalHitChancePercent",
        "cri_dmg" to "CriticalHitDamagePercent", "acc" to "EffectivenessPercent",
        "coop" to "DualAttackChancePercent")
    private val RANK = listOf("Unknown", "Normal", "Good", "Rare", "Heroic", "Epic")
    private val COUNT = mapOf("Normal" to 5, "Good" to 6, "Rare" to 7, "Heroic" to 8, "Epic" to 9)
    private val OFFSET = mapOf("Normal" to 0, "Good" to 1, "Rare" to 2, "Heroic" to 3, "Epic" to 4)
    private val GEAR_BY_TYPE = mapOf(
        "weapon" to "Weapon", "helm" to "Helmet", "armor" to "Armor",
        "neck" to "Necklace", "ring" to "Ring", "boot" to "Boots")
    private val GEAR_BY_LETTER = mapOf(
        "w" to "Weapon", "h" to "Helmet", "a" to "Armor", "n" to "Necklace", "r" to "Ring", "b" to "Boots")
    private val SET = mapOf(
        "set_acc" to "HitSet", "set_att" to "AttackSet", "set_coop" to "UnitySet", "set_counter" to "CounterSet",
        "set_cri_dmg" to "DestructionSet", "set_cri" to "CriticalSet", "set_def" to "DefenseSet",
        "set_immune" to "ImmunitySet", "set_max_hp" to "HealthSet", "set_penetrate" to "PenetrationSet",
        "set_rage" to "RageSet", "set_res" to "ResistSet", "set_revenge" to "RevengeSet", "set_scar" to "InjurySet",
        "set_speed" to "SpeedSet", "set_vampire" to "LifestealSet", "set_shield" to "ProtectionSet",
        "set_torrent" to "TorrentSet", "set_revenant" to "ReversalSet", "set_riposte" to "RiposteSet",
        "set_chase" to "PursuitSet", "set_opener" to "WarfareSet", "set_weak" to "WeakeningSet",
        "set_might" to "FervorSet")
    private val FLAT = setOf("max_hp", "speed", "att", "def")

    private fun round10ths(x: Double): Double {
        val scaled = x * 10
        require(scaled.isFinite() && scaled > Long.MIN_VALUE.toDouble() && scaled < Long.MAX_VALUE.toDouble())
        return scaled.roundToLong() / 10.0
    }

    /** Adds the optimizer fields to a raw item in place; false if the item can't be read. */
    fun convertItem(it: JSONObject): Boolean {
        val type = it.optString("type")
        val gear =
            if (type.isEmpty()) {
                val base = it.optString("code").substringBefore("_")
                GEAR_BY_LETTER[base.takeLast(1)]
            } else {
                GEAR_BY_TYPE[type]
            }
        if (gear == null || SET[it.optString("f")] == null) return false
        it.put("gear", gear)
        val g = it.optInt("g", 0)
        if (g <= 0 || g >= RANK.size) return false
        val rank = RANK[g]
        it.put("rank", rank)
        it.put("set", SET[it.optString("f")])
        if (!it.has("name")) it.put("name", "Unknown")
        it.put("level", it.optInt("level", 0))

        val subs = it.optJSONArray("op") ?: return false
        if (subs.length() == 0) return false
        val count = min(subs.length() - 1, COUNT.getValue(rank))
        it.put("enhance", max((count - OFFSET.getValue(rank)) * 3, 0))

        val mainOp = subs.optJSONArray(0) ?: return false
        val mainRaw = mainOp.optString(0)
        val mainType = STAT[mainRaw] ?: return false
        val mv = it.optDouble("mainStatValue", Double.NaN)
        it.remove("e7gearRecoveredMain")
        val mainValue =
            if (mv.isFinite() && mv > 0.0) {
                if (mainRaw in FLAT) mv else round10ths(mv * 100)
            } else {
                // Box.parseItem already uses op[0] as the +0 main value and grows it 5x at +15.
                // Only recover from an actual finite positive game-provided base; never invent 0.
                val base = mainOp.optDouble(1, Double.NaN)
                if (!base.isFinite() || base <= 0.0) return false
                val recovered = if (mainRaw in FLAT) Math.floor(base * 5) else round10ths(base * 500)
                if (!recovered.isFinite() || recovered <= 0.0) return false
                it.put("e7gearRecoveredMain", true)
                recovered
            }
        if (!mainValue.isFinite() || mainValue <= 0.0) return false
        it.put("main", stat(mainType, mainValue, null, false))

        val acc = linkedMapOf<String?, DoubleArray>()
        val modified = mutableSetOf<String?>()
        for (i in 1 until subs.length()) {
            val op = subs.getJSONArray(i)
            val opType = op.getString(0)
            val annotation = if (op.length() > 2) op.optString(2) else ""
            val t = STAT[opType] ?: return false
            val rawValue = op.optDouble(1, Double.NaN)
            if (!rawValue.isFinite()) return false
            val v = if (opType in FLAT) rawValue else round10ths(rawValue * 100)
            val a = acc[t]
            if (a == null) {
                acc[t] = doubleArrayOf(v, 1.0)
            } else {
                a[0] += v
                if (!a[0].isFinite()) return false
                when (annotation) {
                    "c" -> modified += t
                    "u" -> {}
                    else -> a[1] += 1
                }
            }
        }
        it.put("substats", JSONArray(acc.map { (t, a) -> stat(t, a[0], a[1].toInt(), t in modified) }))
        it.put("ingameId", it.opt("id"))
        it.put("ingameEquippedId", if (it.has("p") && !it.isNull("p")) it.get("p").toString() else "None")
        return true
    }

    private fun stat(type: String?, value: Double, rolls: Int?, modified: Boolean) = JSONObject().apply {
        put("type", type)
        put("value", value)
        if (rolls != null) put("rolls", rolls)
        if (modified) put("modified", true)
    }

    private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
}

