package com.nous.camera.next.capture

/** F10/F13 protocol, independent of phone model. Conditions are user observations. */
internal object GuidedProtocol {
    data class Step(val id: String, val scene: String, val orientation: String?, val stress: Boolean = false)
    data class Check(val id: String, val instruction: String)
    val steps = buildList {
        val scenes = listOf(
            "Luz forte: texto, folhas ou textura fina, sem apontar para o sol.",
            "Contraluz: objeto em sombra perto de uma janela clara.",
            "Pouca luz: objeto estático, sem flash; apoie o telefone se possível.",
            "Movimento: objeto não pessoal em movimento, com iluminação normal.",
            "Cores e detalhes: objetos coloridos, superfície neutra e linhas retas."
        )
        scenes.forEachIndexed { group, scene ->
            repeat(4) { i -> add(Step("scene_%02d".format(java.util.Locale.ROOT, group*4+i+1),
                scene, if (i < 2) "portrait" else "landscape")) }
        }
        repeat(80) { i -> add(Step("stress_%03d".format(java.util.Locale.ROOT,i+21),
            "Stress JPEG: mantenha uma cena não privada, telefone apoiado.",null,true)) }
    }
    val checks = listOf(
        Check("coexistence","Confirme que o Lens original continua instalado e seus dados estão intactos, se aplicável."),
        Check("preview","Compare o enquadramento e a orientação do visor com a câmera original do aparelho."),
        Check("orientation","Confira se as imagens verticais e horizontais ficam corretas em um visualizador independente (use o ZIP exportado)."),
        Check("background","Com o visor ativo, vá à tela inicial, espere alguns segundos e volte. O visor deve voltar sem travar."),
        Check("rotate","Gire o aparelho nas duas direções e confirme que o visor acompanha a orientação."),
        Check("reopen","Saia do laboratório, abra novamente e confira que o roteiro e as fotos continuam disponíveis."),
        Check("interrupt","Em uma captura extra, saia para a tela inicial logo após disparar; volte e confira ausência de travamento ou duplicação."),
        Check("permission","Opcional: revogue a permissão de câmera nas configurações, reabra o app, conceda de novo e confira a recuperação. Não limpe dados."),
        Check("camera_busy","Opcional: se outro app conseguir manter a câmera ocupada, teste a mensagem e a recuperação; pule se o sistema não permitir."),
        Check("preview_10min","Deixe o visor ativo por 10 minutos, com o aparelho apoiado, se não houver calor excessivo. Pare se aquecer ou ficar instável."),
        Check("files","Confira no ZIP que as imagens abrem, não estão vazias e não existem duplicatas inesperadas.")
    )
    fun next(saved: Set<String>): Step? = steps.firstOrNull { it.id !in saved }
    fun percentile(values: List<Double>, p: Double): Double? {
        if (values.isEmpty()) return null
        require(p > 0 && p <= 1)
        val ordered=values.sorted()
        return ordered[(kotlin.math.ceil(p*ordered.size).toInt()-1).coerceIn(0,ordered.lastIndex)]
    }
}
