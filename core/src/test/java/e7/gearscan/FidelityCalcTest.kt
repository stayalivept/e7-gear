package e7.gearscan

import e7.gearscan.calc.Calc
import e7.gearscan.data.Box
import e7.gearscan.data.Content
import e7.gearscan.data.GameHero
import e7.gearscan.data.HeroConfig
import e7.gearscan.data.ImprintMode
import e7.gearscan.data.Stats8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FidelityCalcTest {
    private val base = Stats8(1000.0, 4000.0, 600.0, 100.0, 23.0, 150.0, 0.0, 0.0)
    private val game = GameHero("c0000", "Test", null, null, base, null, "cri", 0.12, listOf("speed" to 10.0))
    private val content = Content.parse(JSONObject().put("version", "test")
        .put("images", JSONObject().put("face", "").put("artifact", ""))
        .put("builds", "").put("sets", JSONArray()).put("heroes", JSONArray())
        .put("artifacts", JSONArray().put(JSONObject().put("code", "a0001").put("name", "Test artifact").put("atk", 100).put("hp", 300))).toString())

    private fun owned(rank: Int?, opt: Int?) = Box(JSONObject().put("heroes", JSONArray().put(JSONObject()
        .put("id", 1).put("code", "c0000").put("name", "Test").put("g", 6).put("z", 4).apply {
            rank?.let { put("d", it) }; opt?.let { put("opt", it) }
        }))).heroes.single()

    @Test fun scanDistinguishesRankAndMode() {
        val t = owned(7, 100001)
        val s = owned(7, 110021)
        val b = owned(3, 110001)
        val l = owned(null, 110001)
        assertEquals(ImprintMode.TEAM, t.imprintMode); assertEquals("SSS", t.imprintLabel)
        assertEquals(ImprintMode.SELF, s.imprintMode)
        assertEquals("B", b.imprintLabel); assertEquals(ImprintMode.TEAM, b.imprintMode)
        assertEquals(ImprintMode.LOCKED, l.imprintMode)
        assertEquals(ImprintMode.UNKNOWN, owned(7, 999).imprintMode)
        assertEquals(4, s.awakening ?: -1)
    }

    @Test fun actualUsesOnlyVerifiedSelfImprint() {
        val cfg = HeroConfig().apply { maxBonuses = false }
        fun cr(rank: Int?, opt: Int?) = Calc.heroBase(game, cfg, "a0001", content, owned(rank, opt)).fixed[4]
        assertEquals(23.0, cr(null, 110001), 0.001)
        assertEquals(23.0, cr(7, 100001), 0.001)
        assertEquals(35.0, cr(7, 110021), 0.001)
        assertEquals(23.0, cr(3, 110021), 0.001)
        assertEquals(23.0, cr(7, 999), 0.001)
        cfg.imprintOverride = 0.08
        assertEquals(31.0, cr(3, 110021), 0.001)
        cfg.imprintOverride = 0.0
        assertEquals(23.0, cr(7, 110021), 0.001)
    }

    @Test fun actualDoesNotAssumeMaxArtifactOrEe() {
        val cfg = HeroConfig().apply { maxBonuses = false; artifact = "a0001" }
        fun atk() = Calc.heroBase(game, cfg, "a0001", content, owned(7, 100001)).fixed
        assertEquals(1000.0, atk()[0], 0.001); assertEquals(100.0, atk()[3], 0.001)
        cfg.artifactLevel = 16
        assertEquals(1000.0, atk()[0], 0.001)
        cfg.artifactStats[0] = 45.0; cfg.artifactStats[1] = 120.0
        assertEquals(1045.0, atk()[0], 0.001); assertEquals(4120.0, atk()[1], 0.001)
        cfg.artifactStats.fill(Double.NaN); cfg.artifactLevel = 30
        assertEquals(1100.0, atk()[0], 0.001); assertEquals(4300.0, atk()[1], 0.001)
        cfg.eeValue = 7.0; assertEquals(107.0, atk()[3], 0.001)
        cfg.baseOverride[0] = 1020.0; assertEquals(1120.0, atk()[0], 0.001)
        cfg.maxBonuses = true; assertEquals(1100.0, atk()[0], 0.001)
    }

    @Test fun actualSettingsPersistWithoutNanJsonAndLegacyRestoresConservatively() {
        val cfg = HeroConfig().apply { maxBonuses = false; artifactLevel = 21; artifactStats[0] = 50.0; baseOverride[1] = 4100.0; imprintOverride = 0.0 }
        val restored = HeroConfig.fromJson(JSONObject(cfg.toJson().toString()))
        assertFalse(restored.maxBonuses); assertEquals(21, restored.artifactLevel ?: -1)
        assertEquals(50.0, restored.artifactStats[0], 0.001); assertTrue(restored.artifactStats[1].isNaN())
        assertEquals(4100.0, restored.baseOverride[1], 0.001)
        assertEquals(0.0, restored.imprintOverride!!, 0.001)
        assertFalse(HeroConfig.fromJson(JSONObject()).maxBonuses)
    }
    @Test fun scannedArtifactIdentityDoesNotAssumeLevelAndStaleCalibrationIsIgnored() {
        val a = e7.gearscan.data.OwnedHero(1, "c0000", "Test", 6, scannedArtifactCode = "a0001")
        val b = e7.gearscan.data.OwnedHero(1, "c0000", "Test", 6, scannedArtifactCode = "ef0002")
        val cfg = HeroConfig().apply { maxBonuses = false }
        assertEquals("a0001", cfg.artifactCode("preset", a))
        assertEquals(1000.0, Calc.heroBase(game, cfg, "a0001", content, a).fixed[0], 0.001)
        cfg.beginCalibration(a); cfg.artifactLevel = 30
        assertEquals(1100.0, Calc.heroBase(game, cfg, "a0001", content, a).fixed[0], 0.001)
        assertFalse(cfg.calibrationCurrent(b))
        cfg.beginCalibration(b)
        assertEquals(null, cfg.artifactLevel)
        assertTrue(cfg.calibrationCurrent(b))
        assertEquals(1000.0, Calc.heroBase(game, cfg, "ef0002", content, b).fixed[0], 0.001)
    }
    @Test fun actualUsesExplicitLevelAndScannedBaseEvenWithoutCatalogueEntry() {
        val h = e7.gearscan.data.OwnedHero(1, "c0000", "Test", 6,
            scannedArtifactCode = "efh99", scannedArtifactLevel = 16,
            scannedArtifactBase = listOf(7.0, 63.0, 0.0), scannedArtifactExperience = 29115)
        val cfg = HeroConfig().apply { maxBonuses = false }
        val fixed = Calc.heroBase(game, cfg, null, content, h).fixed
        assertEquals(1051.8, fixed[0], 0.001)
        assertEquals(4466.2, fixed[1], 0.001)
        cfg.artifact = "a0001"
        assertEquals(1000.0, Calc.heroBase(game, cfg, null, content, h).fixed[0], 0.001)
    }
    @Test fun artifactStatScalingUsesVerifiedGrowthAndRejectsNonIntegralCatalogueBase() {
        assertEquals(16.0, Calc.artifactStatAtLevel(208.0, 0)!!, 0.001)
        assertEquals(118.4, Calc.artifactStatAtLevel(208.0, 16)!!, 0.001)
        assertEquals(84.6, Calc.artifactStatAtLevel(117.0, 21)!!, 0.001)
        assertEquals(208.0, Calc.artifactStatAtLevel(208.0, 30)!!, 0.001)
        assertEquals(null, Calc.artifactStatAtLevel(100.0, 16))
        assertEquals(null, Calc.artifactStatAtLevel(208.0, 31))
    }
    @Test fun resultSortingKeepsOriginalIndicesAndHandlesTies() {
        val scores = listOf(20.0, 100.0, 20.0, null, Double.NaN, 5.0)
        assertEquals(listOf(1, 0, 2, 5, 3, 4), e7.gearscan.opt.sortedResultIndices(scores, false))
        assertEquals(listOf(5, 0, 2, 1, 3, 4), e7.gearscan.opt.sortedResultIndices(scores, true))
        assertEquals(emptyList<Int>(), e7.gearscan.opt.sortedResultIndices(emptyList(), false))
    }

    @Test fun newStatGoalsUseTheirFinalStatAndPersist() {
        val hb = Calc.heroBase(game, HeroConfig(), null, content, owned(null, null))
        val stats = doubleArrayOf(1234.0, 10001.0, 876.0, 222.0, 78.0, 301.0, 95.0, 67.0, 90.0)
        val goals = e7.gearscan.data.Goal.entries.filter { it.stat != null }
        assertEquals(7, goals.size)
        goals.forEach { goal ->
            val req = e7.gearscan.data.Request().apply { this.goal = goal }
            val copy = e7.gearscan.data.Request.fromJson(req.toJson())
            assertEquals(goal, copy.goal)
            val index = goal.stat!!.ordinal
            val obj = e7.gearscan.opt.Objectives.of(copy, hb)
            assertArrayEquals(intArrayOf(index), obj.uses)
            assertEquals(stats[index], obj.eval(stats, 1.0, 1.0), 0.0001)
        }
    }
}
