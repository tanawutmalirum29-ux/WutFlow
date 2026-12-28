package com.wutflow.app


internal data class Recognition(val options: List<Suggestion>,val selected: Identity?,val known: List<Identity>,
                                val candidates: List<Candidate> = emptyList(), val conflict: Boolean = false)

internal object SmartSelection {
        fun decide(raw: List<Suggestion>,ai: Place?,known: List<Identity>): Recognition {
            val choices = raw.filter { it.similarity >= 48 }.sortedByDescending { it.similarity }
                .distinctBy { it.identity.id }.take(3)
            val winner = choices.firstOrNull()?.takeIf {
                it.similarity >= 85 && it.shapeMatches && it.similarity-(choices.getOrNull(1)?.similarity ?: 0) >= 7 &&
                    (ai == null || ObjectClassifier.compatible(it.identity.kind,ai))
            }
            return Recognition(choices,winner?.identity,known)
        }
}
