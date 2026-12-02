package com.nous.camera.core.model

import kotlinx.serialization.Serializable

/**
 * Classificação de cena fotográfica identificada pelo analisador de 3 níveis.
 */
@Serializable
enum class SceneProfile(val displayLabel: String) {
    BALANCED("Luz equilibrada"),
    LOW_LIGHT("Baixa luz"),
    BACKLIT_PORTRAIT("Contraluz no rosto"),
    PORTRAIT_LOW_LIGHT("Retrato em baixa luz"),
    LOW_KEY_NIGHT("Cena noturna intencional"),
    FLAT_CONTRAST("Contraste baixo"),
    OVEREXPOSED("Altas luzes fortes"),
    WARM_COOL_CAST("Desvio de balanço de branco"),
}
