package com.nous.camera.engine

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AutomaticCandidateSelectorTest {
    @Test
    fun selectsHighestScoringQualityPassedCandidate() {
        val result = AutomaticCandidateSelector.select(
            listOf(
                candidate(AutomaticCandidateKind.TONAL, 0.12f),
                candidate(AutomaticCandidateKind.RESTORATION, 0.18f),
                candidate(AutomaticCandidateKind.CLEANUP, 0.15f),
            ),
        )

        assertThat(result.selected?.kind).isEqualTo(AutomaticCandidateKind.RESTORATION)
        assertThat(result.reason).contains("restaurada")
    }

    @Test
    fun failedGateNoMaterialChangeAndNoObjectiveGainAreRejected() {
        val result = AutomaticCandidateSelector.select(
            listOf(
                candidate(AutomaticCandidateKind.TONAL, 0.2f, qualityPassed = false),
                candidate(AutomaticCandidateKind.RESTORATION, 0.3f, materiallyChanged = false),
                candidate(AutomaticCandidateKind.CLEANUP, 0.4f, improvesObjective = false),
            ),
        )

        assertThat(result.selected).isNull()
        assertThat(result.reason).contains("JPEG preservado")
    }

    @Test
    fun exactTieKeepsLessGenerativeTonalCandidate() {
        val result = AutomaticCandidateSelector.select(
            listOf(
                candidate(AutomaticCandidateKind.RESTORATION, 0.2f),
                candidate(AutomaticCandidateKind.CLEANUP, 0.2f),
                candidate(AutomaticCandidateKind.TONAL, 0.2f),
            ),
        )

        assertThat(result.selected?.kind).isEqualTo(AutomaticCandidateKind.TONAL)
    }

    private fun candidate(
        kind: AutomaticCandidateKind,
        score: Float,
        materiallyChanged: Boolean = true,
        qualityPassed: Boolean = true,
        improvesObjective: Boolean = true,
    ) = AutomaticCandidateEvaluation(
        kind = kind,
        materiallyChanged = materiallyChanged,
        qualityPassed = qualityPassed,
        improvesObjective = improvesObjective,
        objectiveScore = score,
    )
}
