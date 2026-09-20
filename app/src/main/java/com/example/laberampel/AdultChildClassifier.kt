package com.example.laberampel

import android.content.Context
import android.util.Log
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Adult/child classifier (DEVELOPMENT_PLAN.md §34.6): logistic regression on the L2-normalised
 * speaker embedding, `p(child) = σ(w·x + b)`, class = p ≥ threshold. The weights are trained by
 * the research harness (`scripts/train_adult_child_classifier.py`) and shipped as
 * `assets/adult_child_logreg.json`; this class only evaluates them.
 *
 * **Never used in Voices mode** (§34.6): a wrong "child" tag on a named row is worse than no tag.
 * It exists for the Adults-vs-children mode, where nothing is clustered and no row is a person.
 *
 * The weights are tied to one embedding model, like remembered profiles are: a file whose
 * `model_id` is not [SpeakerEmbedder.MODEL_ID] is refused, not adapted. [load] returns null when
 * the asset is missing or refused, and the mode is then shown as unavailable in this build.
 */
class AdultChildClassifier(
    val modelId: String,
    private val weights: DoubleArray,
    private val bias: Double,
    val threshold: Float,
) {
    init {
        require(weights.isNotEmpty()) { "empty weight vector" }
        require(weights.all { it.isFinite() } && bias.isFinite() && threshold.isFinite()) { "non-finite parameters" }
        require(threshold in 0f..1f) { "threshold $threshold outside 0..1" }
    }

    val dim: Int get() = weights.size

    /** Probability that [embedding] (any scale; L2-normalised here, as the weights expect) is a
     * child's voice. Double arithmetic so the app reproduces the harness's numbers to 1e-6. */
    fun probabilityChild(embedding: FloatArray): Float = probability(embedding, normalise = true).toFloat()

    /** The raw logistic output; [normalise] = false exists only so a test can show that skipping
     * the L2 normalisation gives a different (wrong) answer. */
    internal fun probability(embedding: FloatArray, normalise: Boolean): Double {
        require(embedding.size == weights.size) { "embedding dim ${embedding.size} != ${weights.size}" }
        var scale = 1.0
        if (normalise) {
            var norm = 0.0
            for (v in embedding) norm += v.toDouble() * v
            scale = if (norm > 0.0) 1.0 / sqrt(norm) else 0.0
        }
        var z = bias
        for (i in weights.indices) z += weights[i] * (embedding[i].toDouble() * scale)
        return 1.0 / (1.0 + exp(-z))
    }

    fun isChild(embedding: FloatArray): Boolean = probabilityChild(embedding) >= threshold

    /** The slot a segment is aggregated under in Adults-vs-children mode. */
    fun classSlot(embedding: FloatArray): Int = if (isChild(embedding)) SLOT_CHILDREN else SLOT_ADULTS

    companion object {
        private const val TAG = "AdultChildClassifier"
        const val ASSET_NAME = "adult_child_logreg.json"

        /** Fixed slots for the two classes, so the aggregator, turn tracker and UI can treat the
         * mode as a two-slot session with fixed names. */
        const val SLOT_ADULTS = 0
        const val SLOT_CHILDREN = 1

        /** Parses the harness's JSON. Throws on a malformed file; returns null if the file is for
         * a different embedding model than [expectedModelId]. */
        fun fromJson(json: String, expectedModelId: String = SpeakerEmbedder.MODEL_ID): AdultChildClassifier? {
            val obj = JSONObject(json)
            val modelId = obj.getString("model_id")
            if (modelId != expectedModelId) return null
            val weightsJson = obj.getJSONArray("weights")
            val weights = DoubleArray(weightsJson.length()) { weightsJson.getDouble(it) }
            return AdultChildClassifier(
                modelId = modelId,
                weights = weights,
                bias = obj.getDouble("bias"),
                threshold = obj.optDouble("threshold", 0.5).toFloat(),
            )
        }

        /** Loads the bundled classifier, or null when the asset is absent, malformed, or for
         * another model -- every one of which means "not available in this build", not a crash. */
        fun load(context: Context): AdultChildClassifier? = try {
            val json = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
            fromJson(json).also {
                if (it == null) Log.w(TAG, "$ASSET_NAME was trained for another embedding model than ${SpeakerEmbedder.MODEL_ID}; refusing")
            }
        } catch (e: java.io.IOException) {
            Log.i(TAG, "no $ASSET_NAME in this build; Adults vs children unavailable")
            null
        } catch (e: Exception) {
            Log.w(TAG, "could not load $ASSET_NAME; Adults vs children unavailable", e)
            null
        }

        fun isAvailable(context: Context): Boolean = load(context) != null
    }
}
