package jp.co.soramitsu.common.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A fresh intersection of chain admission and the serving node's signing capabilities. */
data class TairaSigningPolicy(val algorithms: Set<NexusKeyAlgorithm>) {
    /** Live admission is distinct from the classic key types the picker can offer offline. */
    fun allows(algorithm: NexusKeyAlgorithm): Boolean = algorithm in algorithms

    companion object {
        const val DENIED = "NEXUS_KEY_NOT_ADMITTED"
        const val UNAVAILABLE = "NEXUS_KEY_POLICY_UNAVAILABLE"

        // Iroha Algorithm discriminants, in canonical tag order. V1 permits only ordered subsets.
        private val algorithmNames = NexusKeyAlgorithm.entries.sortedBy { it.wireTag }.map { it.policyName }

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
                        val tag = algorithmNames.indexOf(algorithm)
                        check(tag > previous) { UNAVAILABLE }
                        previous = tag
                    }
                }
            } else {
                payload.names("allowed_signing")
            }
            val curves = if (id == legacy) payload.curves() else null
            return TairaSigningPolicy(NexusKeyAlgorithm.entries.filterTo(mutableSetOf()) {
                val curve = it.curve.toInt()
                it.policyName in nodeNames && curve in nodeCurves && it.policyName in names &&
                    (curves == null || curve in curves)
            })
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
    if (algorithms.none { it.needsAdmission }) return
    val policy = try {
        tairaSigningPolicy()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw IllegalStateException(TairaSigningPolicy.UNAVAILABLE, error)
    }
    check(algorithms.all(policy::allows)) { TairaSigningPolicy.DENIED }
}
