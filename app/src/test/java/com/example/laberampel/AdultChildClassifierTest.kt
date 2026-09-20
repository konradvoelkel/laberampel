package com.example.laberampel

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * [AdultChildClassifier] with synthetic weights (DEVELOPMENT_PLAN.md §34.6): the maths, the
 * L2 normalisation, and the loader's refusal of a file for another embedding model. The JSON
 * half needs `org.json`, which the plain unit-test `android.jar` stubs out; [Paparazzi]'s
 * layoutlib environment has the real one, the same reason [RotaryKnobViewTest] uses it.
 */
class AdultChildClassifierTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "Theme.Laberampel")

    private val weights = DoubleArray(4).also { it[0] = 4.0 } // p(child) rises with the first dimension

    @Test
    fun probabilityIsSigmoidOfTheNormalisedDotProductPlusBias() {
        val clf = AdultChildClassifier("m", weights, bias = 0.0, threshold = 0.5f)
        // Unit vector along dimension 0: z = 4, σ(4) = 0.982.
        assertEquals(0.982f, clf.probabilityChild(floatArrayOf(1f, 0f, 0f, 0f)), 0.001f)
        // Same direction, ten times the scale: normalisation makes it identical.
        assertEquals(0.982f, clf.probabilityChild(floatArrayOf(10f, 0f, 0f, 0f)), 0.001f)
        // Opposite direction: σ(-4) = 0.018.
        assertEquals(0.018f, clf.probabilityChild(floatArrayOf(-1f, 0f, 0f, 0f)), 0.001f)
        // Orthogonal: σ(0) = 0.5.
        assertEquals(0.5f, clf.probabilityChild(floatArrayOf(0f, 1f, 0f, 0f)), 1e-6f)
    }

    @Test
    fun thresholdDecidesTheClassAndTheSlot() {
        val clf = AdultChildClassifier("m", weights, bias = 0.0, threshold = 0.6f)
        assertTrue(clf.isChild(floatArrayOf(1f, 0f, 0f, 0f)))
        assertFalse(clf.isChild(floatArrayOf(0f, 1f, 0f, 0f))) // 0.5 < 0.6
        assertEquals(AdultChildClassifier.SLOT_CHILDREN, clf.classSlot(floatArrayOf(1f, 0f, 0f, 0f)))
        assertEquals(AdultChildClassifier.SLOT_ADULTS, clf.classSlot(floatArrayOf(-1f, 0f, 0f, 0f)))
    }

    @Test
    fun fromJsonParsesTheHarnessFormat() {
        val json = """
            {"model_id": "${SpeakerEmbedder.MODEL_ID}", "input": "l2-normalised embedding",
             "weights": [4.0, 0.0, 0.0, 0.0], "bias": -1.0, "threshold": 0.7,
             "training_set": "synthetic"}
        """.trimIndent()
        val clf = AdultChildClassifier.fromJson(json)
        assertNotNull(clf)
        assertEquals(4, clf!!.dim)
        assertEquals(0.7f, clf.threshold, 1e-6f)
        // σ(4 - 1) = 0.953
        assertEquals(0.953f, clf.probabilityChild(floatArrayOf(1f, 0f, 0f, 0f)), 0.001f)
    }

    @Test
    fun fromJsonRefusesWeightsForAnotherEmbeddingModel() {
        val json = """{"model_id": "titanet-small-v1", "weights": [1.0], "bias": 0.0, "threshold": 0.5}"""
        assertNull(AdultChildClassifier.fromJson(json))
    }

    /**
     * The shipped weights against the harness's own examples (`research/models/
     * adult_child_logreg_examples.json`, copied to test resources): three raw embeddings with the
     * probabilities the Python side computed, to 1e-6 -- and the proof that the L2 normalisation
     * is load-bearing, since the weights were fitted on normalised vectors.
     */
    @Test
    fun shippedWeightsReproduceTheHarnessExamples() {
        val weightsJson = File("src/main/assets/adult_child_logreg.json").readText()
        val clf = AdultChildClassifier.fromJson(weightsJson)
        assertNotNull("the shipped asset must be for ${SpeakerEmbedder.MODEL_ID}", clf)
        val examples = JSONObject(
            javaClass.classLoader!!.getResourceAsStream("adult_child_logreg_examples.json")!!
                .bufferedReader().use { it.readText() },
        )
        assertEquals(SpeakerEmbedder.MODEL_ID, examples.getString("model_id"))
        assertEquals(examples.getDouble("threshold").toFloat(), clf!!.threshold, 1e-6f)
        val list = examples.getJSONArray("examples")
        assertEquals(3, list.length())
        for (i in 0 until list.length()) {
            val example = list.getJSONObject(i)
            val raw = example.getJSONArray("embedding_raw")
            val embedding = FloatArray(raw.length()) { raw.getDouble(it).toFloat() }
            val expected = example.getDouble("p_child")
            assertEquals(example.getString("source"), expected, clf.probability(embedding, normalise = true), 1e-6)
            assertEquals(example.getBoolean("is_child"), clf.isChild(embedding))
            // Without the normalisation the raw embedding's scale (norm well above 1) drives the
            // logit somewhere else entirely.
            assertTrue(
                "unnormalised input must not reproduce the harness number for ${example.getString("source")}",
                abs(clf.probability(embedding, normalise = false) - expected) > 1e-3,
            )
        }
    }

    @Test
    fun loadReturnsNullWithoutTheAssetInsteadOfThrowing() {
        // The asset is produced by the harness (§34.9) and may be absent from a build; the mode
        // must then be unavailable, not crash. Whether it is present here depends on the tree, so
        // only the no-throw contract is asserted, and the availability flag has to agree.
        val loaded = AdultChildClassifier.load(paparazzi.context)
        assertEquals(loaded != null, AdultChildClassifier.isAvailable(paparazzi.context))
    }
}
