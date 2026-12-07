package com.nous.camera.engine

/** Candidates are already rendered and passed through the QualityGate before selection. */
enum class AutomaticCandidateKind { TONAL, RESTORATION, CLEANUP }

data class AutomaticCandidateEvaluation(
    val kind: AutomaticCandidateKind,
    val materiallyChanged: Boolean,
    val qualityPassed: Boolean,
    val improvesObjective: Boolean,
    val objectiveScore: Float,
    val rejectionReason: String? = null,
)

data class AutomaticCandidateSelection(
    val selected: AutomaticCandidateEvaluation?,
    val reason: String,
)

/** Deterministic tie-safe selector for the tonal, restoration and cleanup alternatives. */
object AutomaticCandidateSelector {
    fun select(candidates: List<AutomaticCandidateEvaluation>): AutomaticCandidateSelection {
        val eligible = candidates.filter {
            it.materiallyChanged && it.qualityPassed && it.improvesObjective && it.objectiveScore.isFinite()
        }
        val bestScore = eligible.maxOfOrNull { it.objectiveScore }
        val selected = if (bestScore == null) null else {
            eligible.asSequence()
                .filter { bestScore - it.objectiveScore <= MIN_SELECTION_GAIN }
                .maxByOrNull { it.kind.preference }
        }
        if (selected != null) {
            return AutomaticCandidateSelection(
                selected = selected,
                reason = "${selected.kind.label} superou o objetivo, apresentou mudanca material e passou pelo QualityGate.",
            )
        }
        val detail = candidates.mapNotNull { candidate ->
            candidate.rejectionReason?.let { "${candidate.kind.label}: $it" }
        }.joinToString(" ")
        return AutomaticCandidateSelection(
            selected = null,
            reason = if (detail.isBlank()) {
                "Nenhuma candidata material, aprovada e melhor que a origem; JPEG preservado."
            } else {
                "$detail JPEG preservado."
            },
        )
    }

    private val AutomaticCandidateKind.preference: Int
        get() = when (this) {
            AutomaticCandidateKind.TONAL -> 3
            AutomaticCandidateKind.RESTORATION -> 2
            AutomaticCandidateKind.CLEANUP -> 1
        }

    private val AutomaticCandidateKind.label: String
        get() = when (this) {
            AutomaticCandidateKind.TONAL -> "A candidata tonal"
            AutomaticCandidateKind.RESTORATION -> "A candidata restaurada"
            AutomaticCandidateKind.CLEANUP -> "A candidata de limpeza"
        }

    private const val MIN_SELECTION_GAIN = 0.005f
}
