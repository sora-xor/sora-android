package jp.co.soramitsu.common.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A fresh intersection of chain admission and the serving node's signing capabilities. */
data class TairaSigningPolicy(
    val mlDsa65: Boolean,
    val mlDsa87: Boolean,
    val ed25519: Boolean = true,
    val secp256k1: Boolean = true,
) {
    /** Live admission is distinct from the classic key types the picker can offer offline. */
    fun allows(algorithm: NexusKeyAlgorithm): Boolean = when (algorithm) {
        NexusKeyAlgorithm.ED25519 -> ed25519
        NexusKeyAlgorithm.SECP256K1 -> secp256k1
        NexusKeyAlgorithm.ML_DSA_65 -> mlDsa65
        NexusKeyAlgorithm.ML_DSA_87 -> mlDsa87
    }

    companion object {
        const val DENIED = "NEXUS_KEY_NOT_ADMITTED"
        const val UNAVAILABLE = "NEXUS_KEY_POLICY_UNAVAILABLE"

        // Iroha Algorithm discriminants, in canonical tag order. V1 permits only ordered subsets.
        private val algorithmTags = listOf(
            "ed25519", "secp256k1", "bls_normal", "bls_small", "ml-dsa",
            "gost3410-2012-256-paramset-a", "gost3410-2012-256-paramset-b",
            "gost3410-2012-256-paramset-c", "gost3410-2012-512-paramset-a",
            "gost3410-2012-512-paramset-b", "sm2", "ml-dsa-87", "aigis-sig2-sm3",
        )

        internal fun decode(parameters: JsonObject, capabilities: JsonObject): TairaSigningPolicy {
            val custom = parameters.child("custom")
            val node = capabilities.child("crypto")
            val nodeNames = node.child("sm").names("allowed_signing")
            val nodeCurves = node.child("curves").curves()
            // An upgraded chain can retain its original genesis manifest. As in Iroha's
            // StateParameters.crypto_policy(), a committed V1 policy takes precedence.
            // Only absence permits legacy fallback. An invalid V1 must never authorize a key.
            val modern = "crypto_admission_policy_v1"
            val legacy = "crypto_manifest_meta"
            val id = if (modern in custom) modern else legacy
            val declaration = custom.child(id)
            check(declaration["id"] == JsonPrimitive(id)) { UNAVAILABLE }
            val payload = declaration.child("payload")
            val names = if (id == modern) {
                check(payload.keys == setOf("allowed_algorithms")) { UNAVAILABLE }
                payload.names("allowed_algorithms").also { algorithms ->
                    var previous = -1
                    for (algorithm in algorithms) {
                        val tag = algorithmTags.indexOf(algorithm)
                        check(tag > previous) { UNAVAILABLE }
                        previous = tag
                    }
                }
            } else {
                payload.names("allowed_signing")
            }
            val curves = if (id == legacy) payload.curves() else null
            fun admitted(name: String, algorithm: NexusKeyAlgorithm): Boolean {
                val curve = algorithm.curve.toInt()
                return name in nodeNames && curve in nodeCurves && name in names &&
                    (curves == null || curve in curves)
            }
            return TairaSigningPolicy(
                mlDsa65 = admitted("ml-dsa", NexusKeyAlgorithm.ML_DSA_65),
                mlDsa87 = admitted("ml-dsa-87", NexusKeyAlgorithm.ML_DSA_87),
                ed25519 = admitted("ed25519", NexusKeyAlgorithm.ED25519),
                secp256k1 = admitted("secp256k1", NexusKeyAlgorithm.SECP256K1),
            )
        }

        private fun JsonObject.child(name: String) = this[name] as? JsonObject ?: error(UNAVAILABLE)

        private fun <T> JsonObject.values(name: String, convert: (JsonPrimitive) -> T?): List<T> {
            val array = this[name] as? JsonArray ?: error(UNAVAILABLE)
            check(array.size in 1..256) { UNAVAILABLE }
            return array.map { convert(it as? JsonPrimitive ?: error(UNAVAILABLE)) ?: error(UNAVAILABLE) }
                .also { check(it.toSet().size == array.size) { UNAVAILABLE } }
        }

        private fun JsonObject.names(name: String) = values(name) {
            it.content.takeIf { label -> it.isString && label.isNotBlank() && label == label.trim() }
        }

        private fun JsonObject.curves() = values("allowed_curve_ids") {
            it.intOrNull?.takeIf { curve -> !it.isString && curve in 1..255 }
        }
    }
}

fun interface TairaSigningPolicySource {
    suspend fun tairaSigningPolicy(): TairaSigningPolicy
}

/** Read outside wallet and signing locks. Nothing is cached across a review or a policy change. */
suspend fun TairaSigningPolicySource.requireTairaSigning(vararg algorithms: NexusKeyAlgorithm) {
    if (algorithms.none { it.isPostQuantum }) return
    val policy = try {
        tairaSigningPolicy()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw IllegalStateException(TairaSigningPolicy.UNAVAILABLE, error)
    }
    check(algorithms.all(policy::allows)) { TairaSigningPolicy.DENIED }
}
