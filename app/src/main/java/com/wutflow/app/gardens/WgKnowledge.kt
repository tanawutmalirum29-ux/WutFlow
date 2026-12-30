package com.wutflow.app.gardens

/**
 * Small game-specific, local evidence table. It only ranks already eligible
 * actions; a learned value never relaxes recognition, payment or exit guards.
 * Raw screen images, account data, and WF/WP labels do not enter this store.
 */
internal class WgKnowledge {
    private data class Evidence(val wins: Int, val attempts: Int)
    private val evidence = LinkedHashMap<String, Evidence>(64, 0.75f, true)
    private val capacity = 256
    private val maxObservations = 100

    private fun clean(value: String): String? {
        val s = value.trim().lowercase(java.util.Locale.ROOT)
        return s.takeIf { it.length in 1..48 && it.matches(Regex("[a-z0-9_.-]+")) }
    }

    private fun keys(label: String, targetIds: Set<String>): List<String> {
        val objectId = clean(label) ?: return emptyList()
        val targets = targetIds.mapNotNull(::clean).distinct().sorted().take(8)
        return if (targets.isEmpty()) emptyList() else targets.map { "$objectId:$it" }
    }

    @Synchronized fun score(label: String, targetIds: Set<String>): Int {
        // Laplace smoothing plus a minimum of 3 independent observations
        // prevents a single apparent success from dominating board logic.
        val votes = keys(label, targetIds).mapNotNull { evidence[it] }
            .filter { it.attempts >= 3 }.map { e ->
                val ratio = (e.wins + 1.0) / (e.attempts + 2.0)
                kotlin.math.round((ratio - 0.5) * 6.0).toInt().coerceIn(-3, 3)
            }
        return if (votes.isEmpty()) 0 else kotlin.math.round(votes.average()).toInt()
    }

    @Synchronized fun record(label: String, targetIds: Set<String>, success: Boolean) {
        for (key in keys(label, targetIds)) {
            val previous = evidence[key] ?: Evidence(0, 0)
            val base = if (previous.attempts >= maxObservations)
                Evidence(previous.wins / 2, previous.attempts / 2) else previous
            evidence[key] = Evidence(base.wins + if (success) 1 else 0, base.attempts + 1)
            while (evidence.size > capacity) evidence.remove(evidence.keys.first())
        }
    }

    @Synchronized fun serialize(): String = buildString {
        append("WGK1\n")
        for ((key, e) in evidence) append(key).append('\t').append(e.wins)
            .append('\t').append(e.attempts).append('\n')
    }

    /** Validates the entire persisted snapshot before changing live data. */
    @Synchronized fun restore(serialized: String): Boolean {
        if (serialized.length > 32_768) return false
        val lines = serialized.lineSequence().toList()
        if (lines.firstOrNull() != "WGK1") return false
        val restored = LinkedHashMap<String, Evidence>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            val fields = line.split('\t')
            if (fields.size != 3) return false
            val key = fields[0]
            val parts = key.split(':')
            if (parts.size != 2 || parts.any { clean(it) != it } || key in restored) return false
            val wins = fields[1].toIntOrNull() ?: return false
            val attempts = fields[2].toIntOrNull() ?: return false
            if (attempts !in 1..maxObservations || wins !in 0..attempts) return false
            restored[key] = Evidence(wins, attempts)
            if (restored.size > capacity) return false
        }
        evidence.clear()
        evidence.putAll(restored)
        return true
    }
}
