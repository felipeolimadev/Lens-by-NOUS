# Lens Android: handoff de diagnóstico para Gemini

Documento preparado para orientar a investigação e correção dos problemas observados no teste real do Lens no Poco X8 Pro. Separa evidência confirmada de hipóteses, para não tratar suspeitas como causa comprovada.

## Contexto do teste

- Aparelho: Poco X8 Pro, Android 17.
- Pacote e versão: `com.nous.camera`, versão `1.0.0`.
- Fluxo: foto capturada pela câmera traseira do Lens, revelada no app e exportada pelo botão **Salvar pacote ZIP**.
- ZIP criado no aparelho em `Download/NOUS/NOUS_Diagnostic_1796845008035.zip` e copiado para análise. O ZIP contém `processing-log.txt`, `manifest.txt`, `original.jpg` e `processed.jpg`.
- Imagens têm 3072 × 4096 pixels. O original e o resultado não foram enviados a nenhum serviço externo.

## Problemas confirmados

### 1. Nenhuma inferência neural foi executada

O log registra:

```text
model.adaptive_photo_net.status=unavailable
model.adaptive_photo_net.failure=Modelo não instalado
model.AdaptivePhotoNet.outcome=fallback:unavailable
router.models_executed=none
```

O acelerador reportado foi `FrequencySeparation (Kotlin/OpenCV)`. As saídas da LUT e da síntese de textura também não foram reportadas como execução concluída. Logo, esta captura não comprova uma melhoria por IA. O primeiro teste de seguimento deve baixar o AdaptivePhotoNet em Ajustes e repetir a captura/revelação, conferindo o resultado de inferência no novo ZIP.

### 2. A tela descreve operações planejadas como aplicadas

A Sala de Revelação mostrou **“Contraluz no rosto: 4 ajustes aplicados”** e listou revelação paramétrica, LUT, reluzimento de retrato e síntese de textura. No registro, essas entradas aparecem como `operation.planned`; o roteador informa `router.models_executed=none`. Isso deixa o usuário sem distinção entre etapas planejadas, etapas realmente executadas e fallbacks.

Corrigir a telemetria/UI para cada etapa ter resultado explícito, por exemplo: `planned`, `executed`, `skipped`, `model_unavailable`, `failed` ou `fallback`. Operações matemáticas sem modelo também devem ter confirmação de execução separada do plano.

### 3. Detector não encontrou o rosto visível na foto

Diagnóstico registrado:

```text
scene=BACKLIT_PORTRAIT
portrait=false; faces=0; night=false
```

A imagem tem uma pessoa claramente visível. Como consequência, o plano dispensou `FACE_DETAIL_RESTORATION` com motivo “Nenhum rosto detectado para restauração facial”. A classificação de contraluz e a detecção facial estão em desacordo.

Investigar orientação dos pixels/EXIF e a entrada do ML Kit. `MlKitFaceAnalyzer.detectAndMeasure` fornece `InputImage.fromBitmap(proxyBitmap, 0)`, portanto pressupõe que os pixels já estejam normalizados para orientação vertical.

### 4. Orientação da captura parece incorreta ou ausente

No ZIP, o EXIF do `original.jpg` tem orientação `0` (valor inválido/indefinido); o `processed.jpg` tem orientação `1` (normal). A imagem aparece girada lateralmente quando aberta, apesar de ser 3072 × 4096. O preview da câmera no aparelho também mostrava a pessoa girada.

`CameraScreen.kt`, próximo à construção de `ImageCapture.Builder`, configura qualidade e flash, mas não chama `setTargetRotation`. Verificar a rotação da tela/display ao criar e atualizar `Preview` e `ImageCapture`, e validar os pixels e o EXIF produzidos em orientações retrato e paisagem. Não assumir que só o preview visual corrige a orientação gravada.

Essa evidência torna a rotação uma causa provável da falha de detecção facial, mas ainda não prova causalidade. Corrigir e repetir um caso de retrato em contraluz.

### 5. A saída visual praticamente não mudou

O QualityGate registrou:

```text
quality.passed=true
quality.ssim=1.00000
quality.highlight_clip_delta=0.00000
quality.recommended_alpha=1.00000
```

A comparação local das imagens mostrou diferença média por canal abaixo de 0,7 em RGB, compatível com recodificação JPEG, e nenhuma diferença relevante na comparação reduzida. Portanto, apesar de a tela aprovar o resultado, não houve melhoria visual perceptível nesta captura.

O relatório também inclui a nota `Nitidez perceptual fora do intervalo seguro, intensidade reduzida`, embora recomende alpha `1.0` e a tela estivesse em 100%. Investigar se a nota descreve uma tentativa interna, uma redução real da intensidade ou está inconsistente com o valor final.

## Pontos de código relevantes

- `app/src/main/kotlin/com/nous/camera/feature/camera/CameraScreen.kt`: configuração/binding dos casos de uso de câmera e captura JPEG; revisar rotação alvo e orientação gravada.
- `app/src/main/kotlin/com/nous/camera/core/media/ExifBitmapLoader.kt`: aplica transformações com base no EXIF. Orientação `0` segue o ramo padrão sem rotação.
- `app/src/main/kotlin/com/nous/camera/engine/analyzer/MlKitFaceAnalyzer.kt`: recebe bitmap já orientado e chama `InputImage.fromBitmap(..., 0)`.
- `app/src/main/kotlin/com/nous/camera/engine/analyzer/DefaultImageAnalyzer.kt`: coleta rostos e classifica cena; registrar também erros/estado indisponível do detector, não só `faces=0`.
- `app/src/main/kotlin/com/nous/camera/engine/router/AdaptivePhotoNetRunner.kt`: o modelo não instalado resulta em saída nula/status indisponível.
- `app/src/main/kotlin/com/nous/camera/engine/router/DefaultEnhancementRouter.kt`: runners podem retornar `null`; rastrear tentativa, sucesso e fallback por etapa.
- `app/src/main/kotlin/com/nous/camera/engine/DefaultPhotoEnhancementOrchestrator.kt`: liga diagnóstico, plano, roteador e QualityGate.
- `app/src/main/kotlin/com/nous/camera/core/model/ProcessingLogFormatter.kt`: formata o log exportado.
- `app/src/main/kotlin/com/nous/camera/core/media/ProcessingDiagnosticExporter.kt`: ZIP com imagens e log.
- `app/src/main/kotlin/com/nous/camera/feature/reveal/RevealScreen.kt` e `RevealViewModel.kt`: rótulo “ajustes aplicados”, intensidade, copiar log e exportação.

## O que pedir ao Gemini

1. Corrigir rotação/orientação da captura de forma consistente em retrato e paisagem, incluindo a orientação dos pixels, EXIF, análise facial e imagem exportada.
2. Corrigir a causa de `faces=0` no retrato visível e adicionar cobertura de teste para EXIF ausente/normal/inválido e rotações 90/180/270.
3. Garantir que a UI não chame etapas de “aplicadas” sem confirmação do roteador; relatar fallbacks e indisponibilidade de modelos com clareza.
4. Manter o fluxo offline e não incluir pixels, URI, nome de arquivo ou conteúdo pessoal dentro de `processing-log.txt`.
5. Testar com AdaptivePhotoNet instalado e ausente; validar contraluz com rosto detectado, fallback e QualityGate. Comparar original e final, além de confirmar os campos `models_executed`, status do modelo, SSIM e intensidade final no ZIP.
6. Preservar o fluxo oficial do repositório: APK completo compilado na VM `android-vm`; nunca remover dados do app no aparelho sem autorização explícita.

## Limites da evidência

- O modelo AdaptivePhotoNet estava ausente durante a captura analisada. Não se pode concluir como o modelo se comportará após instalação.
- A rotação EXIF inválida e o rosto não detectado ocorreram juntos. É uma hipótese forte para investigação, não uma causa provada.
- O campo `quality.passed=true` significa que a validação não rejeitou a saída; não demonstra preferência humana nem melhoria visual.
- As medições e conclusões neste documento referem-se somente à captura descrita acima.
