# PLAN.md: Plano de Desenvolvimento e Arquitetura do NOUS-Camera

## 1. Visão do Produto e Escopo Confirmado

O **NOUS-Camera** é um aplicativo Android nativo de fotografia computacional e revelação automática 100% offline. Ao fotografar pela câmera própria ou importar uma imagem da galeria, o aplicativo diagnostica matematicamente e semanticamente os problemas reais da cena, executa apenas as correções justificadas preservando a resolução nativa do sensor e entrega o resultado com comparador Antes/Depois e controle contínuo de intensidade.

### Decisões de Produto Consolidadas
- **Porta de Entrada (MVP):** Câmera nativa integrada (`CameraX`) + importação direta da galeria (`Android Photo Picker`).
- **Foco Fotográfico:** Fotografia geral (paisagens, cenas noturnas, comida, ambientes internos) com **pipeline prioritário para retratos** (detecção de rostos, recuperação seletiva de contraluz facial e proteção de tons de pele).
- **Execução:** **100% offline no dispositivo**, calibrado para rodar com folga de memória e baixa latência em aparelhos como o **Poco X8 Pro (8 GB de RAM, SoC MediaTek)**.
- **Experiência Pós-Captura:** Processamento automático imediato seguido da **Sala de Revelação**, contendo diagnóstico transparente, cortina óptica Antes/Depois e dial Vernier de intensidade global (`0%` a `100%`).
- **Escopo de Modelos no MVP vs v2:** MVP focado em alta resolução rápida (`OpenCV/C++` + `ML Kit` + `Zero-DCE++` / `SCI` via mapas de curvas upsampled); modelos pesados de difusão/relighting (`IC-Light` 4-5 GB) e restauração densa (`Retinexformer`) ficam isolados para a Fase v2.
- **Direção Visual:** Sistema *Optical Rangefinder & Baryta Darkroom* documentado em [DESIGN.md](./DESIGN.md), sob filtro rigoroso `antislop` (modo `during`).

### Rota Auto, diferenças desta branch frente à v1.1.0
- A captura automática passa a entrar numa fila persistente Room, com tentativas, estado e URIs de origem e saída. A miniatura segue a origem enquanto a captura está em fila ou processamento e passa a apontar para o resultado salvo quando concluído. A ação de revelar continua abrindo a origem original.
- A rota de captura pode usar RAW multi-frame e fusão apenas quando o aparelho oferecer suporte; falha ou indisponibilidade retorna ao JPEG original. Isso acrescenta uma rota de captura à v1.1.0, sem remover a revelação manual existente.
- A seleção automática exige mudança material, `QualityReport.passed` e melhora objetiva adequada à cena. Retrato em contraluz requer sujeito mais legível com fundo preservado; baixa luz requer ganho em sombras sem aumento de ruído ou clipping. Empate, erro de pontuação ou reprovação mantém a origem.
- A análise e o processamento ficam no aparelho. Reconstrução seletiva condicionada a máscara pode ser testada como candidata local; geração e remoção de elementos não estão ativas. Não há modelos de difusão introduzidos na rota Auto.
- A validação de hardware segue fases: testes determinísticos JVM; build Android na VM builder; exercício no Poco X8 Pro para suporte RAW, resultado visual, pico de memória e comportamento térmico; medição de cada acelerador/modelo antes de habilitá-lo. Ainda não há medições de aparelho registradas para esta branch.


---

## 2. Arquitetura Técnica e Stack Android

### Stack Principal
- **Linguagem e UI:** Kotlin 2.x + Jetpack Compose com `MaterialExpressiveTheme` (Material 3 Expressive), `enableEdgeToEdge()`, `WindowSizeClass` adaptativo e `Jetpack Navigation 3` tipado.
- **SDKs Android:** `compileSdk = 37`, `targetSdk = 36`, `minSdk = 26`.
- **Injeção de Dependências e Persistência:** Hilt + Room (histórico do Rolo NOUS e metadados de diagnóstico) + Preferences DataStore (calibração do usuário e tema).
- **Câmera:** Jetpack `CameraX` (`Preview`, `ImageCapture` em qualidade máxima JPEG com preservação EXIF via `ExifInterface`, e `ImageAnalysis` YUV_420_888 em `640x480` limitado a 4 fps para telemetria ao vivo no visor).
- **Visão Clássica e Processamento Nativo:** OpenCV Android SDK (ou módulo C++ via JNI/NDK com NEON) + shaders `AGSL` / `RuntimeShader` (Android 13+, com fallback Vulkan/CPU para APIs 26-32) para blend em tempo real a 60fps no slider de intensidade.
- **Análise Semântica Leve:** Google ML Kit Face Detection (modelo bundled offline) + ML Kit Subject/Selfie Segmentation (geração de máscara suave para iluminação seletiva de retratos).
- **Inferência Neural On-Device:**
  - **Primário:** `LiteRT 2.3.0` (`com.google.ai.edge.litert:litert` + `litert-gpu`) usando `CompiledModel` confinado em thread única com fallback automático `GPU -> CPU` e `TensorBuffer` reutilizável.
  - **Secundário (quando o grafo exigir operadores específicos ONNX):** `ONNX Runtime Mobile` (`com.microsoft.onnxruntime:onnxruntime-android`) com XNNPACK habilitado em CPU FP32/FP16.
  - *Nota para MediaTek (Poco X8 Pro):* Nunca depender exclusivamente de `NNAPI` sem fallback validado; priorizar `LiteRT GPU (OpenCL/GLES)` e `CPU XNNPACK/NEON` com benchmark real no aparelho.

### Estratégia de Preservação de Resolução Nativa (Zero Estouro de RAM)
Passar uma foto de 12 MP (`4000x3000`) ou 48 MP diretamente dentro de uma CNN consome gigabytes de tensores intermediários e destrói poros/texturas finas. O NOUS-Camera resolve isso com **Inferência Guiada por Mapas de Curva em Dupla Escala**:
1. Decodifica a foto original mantendo o buffer `Bitmap` nativo (limitado com segurança a até `16 MP` em dispositivos de 8 GB RAM para manter pico abaixo de `250 MB`).
2. Gera um proxy subamostrado (`384x384` ou `512x512`) em `<10 ms`.
3. Executa o diagnóstico completo e os modelos neurais leves (`Zero-DCE++` ou `SCI`) sobre o proxy para estimar **mapas suaves de parâmetros de iluminação** (8 mapas de curvas tonais `A_1..A_8` ou mapa de iluminância).
4. Faz upsampling guiado/bilateral do mapa de parâmetros para a resolução nativa e aplica a equação polinomial pixel a pixel em C++/NEON ou GPU sobre os pixels originais da lente, preservando 100% da nitidez óptica e textura real da pele.

---

## 3. Pipeline de Fotografia Computacional em 4 Estágios

### Estágio 1: `ImageAnalyzer` (Diagnóstico em 3 Níveis)
- **Nível A: Matemática Clássica Ultrarrápida (`<15 ms`, zero rede neural)**
  - Histograma de luminância (`Y`): média, mediana, percentis `P05`, `P50`, `P95`.
  - Severidade de sombras fechadas (`% pixels com Y < 8`) e altas-luzes estouradas (`% pixels com Y > 247`).
  - Contraste global e local: intervalo interpercentil (`P95 - P05`) e desvio padrão em blocos.
  - Nitidez: variância do operador Laplaciano normalizada pelo brilho.
  - Ruído: desvio absoluto mediano (MAD) das altas frequências em regiões planas escuras.
  - Cor e Balanço de Branco: desvio médio dos canais `a*` e `b*` no espaço CIE LAB e distribuição de saturação HSV.
- **Nível B: Semântica Facial e Assunto (`<25 ms`)**
  - Detecção de rostos e landmarks via ML Kit.
  - Extração de máscara alfa suave do sujeito/rosto apenas quando rostos são detectados.
- **Nível C: Diagnóstico Condicional Especializado**
  - **Detecção de Contraluz em Retrato:** compara luminância média da região facial (`faceY`) contra luminância do fundo (`bgY`). Se `bgY - faceY > limiar` e `faceY` estiver baixo, aciona preenchimento seletivo de luz no rosto sem estourar o céu/fundo.
  - **Proteção de Cena Noturna Intencional:** diferencia foto subexposta acidental (histograma comprimido sem pontos de luz nem contraste) de foto noturna estética/low-key (fundo escuro intencional com altas-luzes pontuais bem definidas e assunto já bem iluminado), evitando lavar o céu noturno.

### Estágio 2: `DecisionEngine` (Motor Determinístico Auditável)
Módulo Kotlin puro (sem dependências Android) que recebe `ImageDiagnosis` e devolve `EnhancementPlan`:
- Lista ordenada de operações com parâmetros contínuos calculados proporcionalmente à severidade do problema (nunca binário bruto).
- Registro explícito de `appliedOperations` e `skippedOperations` com justificativas legíveis para exibição na tira de diagnóstico da UI.
- Curto-circuito de proteção: se todos os indicadores estiverem dentro da faixa ótima, retorna plano vazio (`PhotoAlreadyBalanced`), preservando a foto intacta.

### Estágio 3: `ModelRouter` (Execução Modular das Operações)
Ordem canônica de execução quando selecionadas pelo `DecisionEngine`:
1. **`EXPOSURE_CURVE_RECOVERY` (`Zero-DCE++` ou `SCI` em LiteRT/ONNX):** recupera subexposição global e sombras densas via mapas de curvas tonais aplicados na resolução nativa.
2. **`PORTRAIT_SELECTIVE_FILL` (Curva Linear RGB + Máscara Suave):** levanta meios-tons e sombras especificamente sobre rostos/sujeito em contraluz, mantendo proteção de cor de pele no corredor natural CIE LAB.
3. **`WHITE_BALANCE_CORRECTION` (Shades of Gray / LAB Neutralization):** corrige dominantes amareladas de tungstênio ou esverdeadas de fluorescente com trava de segurança sobre tons de pele.
4. **`LOCAL_CONTRAST_CLAHE` (OpenCV LAB `L*` CLAHE):** aplica equalização adaptativa limitada (`clipLimit` suave entre `1.2` e `2.0`) exclusivamente no canal de luminância `L*`, evitando saturação artificial de cores.
5. **`SHADOW_CHROMA_DENOISE` (Filtro Bilateral / Chroma Denoise em `a*b*`):** acionado quando o ganho de exposição levanta ruído colorido nas sombras.
6. **`OPTICAL_MICRO_SHARPEN` (Unsharp Mask com limiar de ruído):** acionado apenas em fotos levemente suaves sem ruído alto, evitando amplificar granulação.

### Estágio 4: `QualityGate` (Validação Anti-Degradação)
Executado após o pipeline para impedir que o processamento piore uma fotografia:
- **Trava de Estouro de Luz (`Highlight Guard`):** se o clipping de altas-luzes crescer mais que `1.5%` em relação à original, aplica compressão suave de ombro tonal (highlight roll-off) ou reduz o peso da etapa de exposição.
- **Trava de Fidelidade Estrutural (`SSIM`):** calcula SSIM de luminância no proxy; se cair abaixo do piso de segurança (`0.72`) ou gerar halos visíveis, reduz automaticamente o `alpha` recomendado.
- **Trava de Tom de Pele (`Skin Hue Lock`):** verifica se o ângulo de matiz na máscara facial desviou para magenta ou verde; em caso positivo, restaura a crominância original da pele mantendo apenas o ganho de luminância.
- Entrega os dois buffers (`Original` e `Revelada 100%`) para a `RevealScreen`, permitindo que o usuário ajuste livremente de `0%` a `100%` (com opção até `120%` apenas se sem clipping).

---

## 4. Estrutura de Módulos e Pacotes do Projeto

```text
NOUS-Camera/
├── AGENTS.md                        # Guia mestre de arquitetura, UI, builds e regras para agentes
├── DESIGN.md                        # Sistema visual, tokens, estados e diretrizes antislop
├── PLAN.md                          # Este plano arquitetural e roadmap de engenharia
├── gradle/libs.versions.toml        # Version Catalog centralizado
└── app/
    └── src/
        ├── main/
        │   ├── assets/models/       # Pesos leves (.tflite / .onnx): zero_dce_pp, sci
        │   └── kotlin/com/nous/camera/
        │       ├── core/
        │       │   ├── designsystem/# MaterialExpressiveTheme, ColorScheme, Typography, Spacing, Componentes Ópticos
        │       │   ├── model/       # ImageDiagnosis, EnhancementPlan, PhotoRecord, HardwareTelemetry
        │       │   ├── database/    # Room (histórico do Rolo NOUS + diagnósticos salvos)
        │       │   └── datastore/   # Preferências do usuário (tema, modo de arquivo, intensidade padrão)
        │       ├── engine/
        │       │   ├── analyzer/    # Níveis A (OpenCV/Math), B (ML Kit Face/Mask) e C (Contraluz/Noite)
        │       │   ├── decision/    # DecisionEngine determinístico puro e calibrável
        │       │   ├── router/      # Inferência LiteRT/ONNX (Zero-DCE++/SCI) + Upsampling Resolução Cheia + LAB CLAHE
        │       │   └── quality/     # QualityGate (SSIM, Highlight Guard, Skin Hue Lock)
        │       ├── feature/
        │       │   ├── camera/      # CameraScreen (CameraX, telemetria ao vivo 4fps, estados de permissão)
        │       │   ├── reveal/      # RevealScreen (Cortina Antes/Depois, Dial Vernier 60fps, tira de diagnóstico)
        │       │   ├── roll/        # RollScreen (Grade virtualizada, filtros, layout adaptativo 2 painéis)
        │       │   └── settings/    # SettingsScreen (Tema Escuro/Baryta, cópia original, status real de hardware)
        │       └── navigation/      # Rotas tipadas Jetpack Navigation 3
        └── test/                    # Testes unitários JUnit + Google Truth + Fakes (sem Mockito em CameraX)
```

---

## 5. Roadmap Incremental em 6 Fases

### Fase 1: Fundação, Build e Sistema Visual (`core:designsystem` + `navigation`)
- Configurar projeto Kotlin + Compose (`compileSdk = 37`, `minSdk = 26`), Version Catalog (`libs.versions.toml`), Hilt, Room, DataStore e `Navigation 3`.
- Implementar `NousTheme` (`MaterialExpressiveTheme`) com as paletas **Optical Matte Carbon** e **Warm Baryta Paper**, tipografia (`Plus Jakarta Sans` + `JetBrains Mono` tabular) e `LocalSpacing`.
- Construir e validar via `@Preview` (`compose-preview-mcp` / `android preview`) os componentes assinados: `ShutterButton`, `VernierIntensitySlider`, `OpticalSplitCurtain`, `DiagnosticSummarySheet` e estados vazios/erro/permissão.

### Fase 2: Motor de Diagnóstico (`ImageAnalyzer` + `DecisionEngine`)
- Integrar OpenCV / rotinas rápidas de histograma, clipping, Laplaciano, estimativa de ruído e análise CIE LAB (`Nível A`).
- Integrar ML Kit Face Detection e máscara de retrato (`Nível B`) + heurística de contraluz facial e cena noturna intencional (`Nível C`).
- Implementar `DecisionEngine` determinístico com suíte completa de testes unitários cobrindo cenas reais (retrato contra janela, foto noturna urbana, ambiente interno amarelado, foto ao sol já equilibrada).

### Fase 3: Modelos Leves On-Device e Resolução Nativa (`ModelRouter` + `QualityGate`)
- Converter/validar pesos de `Zero-DCE++` e `SCI` em `.tflite` (`LiteRT 2.3.0 CompiledModel` com thread única dedicada e `TensorBuffer` reutilizado) ou `.onnx` (`ONNX Runtime Mobile`).
- Implementar pipeline de aplicação de mapas de curvas em resolução nativa (12 MP+) + preenchimento seletivo facial + `CLAHE` no canal `L*` + correção suave de balanço de branco.
- Implementar `QualityGate` (controle de clipping, proteção de matiz de pele e SSIM) e validar memória/latência na meta de `< 1.5 s` em fotos de 12 MP no Poco X8 Pro.

### Fase 4: Câmera Nativa e Fluxo de Galeria (`feature:camera`)
- Implementar `CameraScreen` com `CameraX` (`Preview` + `ImageCapture` qualidade máxima + `ImageAnalysis` 4 fps para dica óptica discreta no topo).
- Implementar ciclo completo de permissões (`PrimingCard` contextual antes do prompt do sistema + `DeniedCard` com atalho para Configurações e fallback imediato de `Importar da Galeria` via `PickVisualMedia`).
- Garantir preservação integral de orientação e metadados EXIF (data, lente, ISO, exposição, GPS se presente).

### Fase 5: Sala de Revelação, Rolo NOUS e Adaptação Dobráveis/Tablets (`feature:reveal`, `roll`, `settings`)
- Construir `RevealScreen` com blend em tempo real a 60fps (`AGSL` / `Bitmap` pré-alocado), cortina Antes/Depois + seletor acessível (`Original | Dividir | Revelada`) e gaveta expansível do diagnóstico.
- Construir `RollScreen` persistido via Room + `MediaStore` (`Pictures/NOUS`), filtros rápidos e layout adaptativo de dois painéis em `WindowSizeClass` expandida.
- Construir `SettingsScreen` com alternância funcional de tema, política de backup do arquivo original e leitura honesta do acelerador ativo em runtime.

### Fase 6: Calibração Fotográfica, Benchmark no Poco X8 Pro e Preparação v2
- Calibrar limiares do `DecisionEngine` com bateria de 50+ fotografias diversas (diferentes tons de pele, baixa luz, neon, paisagens, retratos contra o sol).
- Medir latência real, pico de heap nativo e aquecimento térmico na VM/dispositivo via `adb` e `android-profiler`.
- Deixar interface de plugin interno (`EnhancementStage`) pronta para acoplar na v2 pacotes opcionais sob demanda (`Retinexformer` tiled e `IC-Light` ONNX FP16).

---

## 6. Riscos Técnicos e Mitigações

| Risco | Impacto | Mitigação Arquitetural |
|---|---|---|
| Estouro de memória (`OutOfMemoryError`) em fotos de 48 MP/50 MP | Crash na captura ou importação | Decodificar com `inSampleSize` inteligente limitando o buffer de trabalho a `12 MP - 16 MP` (~4608x3456), rodar inferência em proxy `512p` e reciclar buffers nativos imediatamente. |
| Incompatibilidade da NPU MediaTek via NNAPI | Falha silenciosa ou lentidão extrema | Usar `LiteRT 2.3.0` (`Accelerator.GPU` com fallback `Accelerator.CPU`) e `ONNX Runtime XNNPACK`, medindo `model.run` + leitura do buffer juntos no warm-up. |
| Tons de pele artificiais ou acinzentados após correção de contraste | Perda de naturalidade em retratos | Aplicar `CLAHE` apenas na luminância `L*` (nunca em RGB direto) e travar desvios cromáticos na máscara facial (`Skin Hue Lock` no `QualityGate`). |
| Foto noturna intencional ficar lavada e ruidosa | Degradação estética grave | Detectar assinatura `LowKeyNightScene` no Nível C (alto contraste puntual + fundo negro limpo) e reduzir drasticamente ou cancelar o ganho global de sombra. |
| Rotação incorreta ou perda de EXIF ao salvar JPEG processado | Fotos deitadas na galeria ou sem data/câmera | Normalizar rotação na entrada lendo `ExifInterface` e copiar todas as tags EXIF originais para o arquivo final salvo no `MediaStore`, resetando `TAG_ORIENTATION = ORIENTATION_NORMAL`. |

## 7. Spike de Edição Generativa Local (DreamLite Mobile / BlazeEdit)

Esta trilha é experimental e não substitui o pipeline fiel do MVP. Pesos de modelos aprovados para redistribuição podem ser incluídos no APK, com licença, origem, tamanho e SHA-256 registrados. Modelos sem licença confirmada não podem ser empacotados. Nenhuma imagem ou instrução do usuário pode ser enviada a serviços remotos.

### Situação da pesquisa
- **DreamLite Mobile:** checkpoint `carlofkl/DreamLite-mobile`, 0,39B parâmetros, variante destilada de 4 passos e resolução anunciada de 1024x1024. A pipeline depende de Qwen3-VL, U-Net customizada e VAE; os exemplos oficiais usam Diffusers/PyTorch e os resultados móveis publicados são para iPhone, não Android/MediaTek. O model card declara CC BY-NC 4.0 e o repositório limita os pesos a uso não comercial/pesquisa. Não oferecer download até validar a licença para o uso pretendido e obter conversão/runtime Android local utilizável.
- **BlazeEdit:** o artigo descreve 195M parâmetros, tarefas de tom e relighting e inferência reportada em Pixel 10. Nesta pesquisa não foi localizado checkpoint oficial público no Hugging Face nem licença dos pesos. Sem esses itens, não catalogar nem oferecer download.
- **Poco X8 Pro:** nenhum resultado consultado demonstra execução destes checkpoints no Dimensity do dispositivo. Compatibilidade e consumo de memória permanecem não verificados.

### Critérios para desbloquear integração
1. Confirmar checkpoint oficial, licença aplicável aos pesos e permissão de uso/distribuição via download no app.
2. Demonstrar conversão e inferência Android offline em runtime compatível, incluindo tamanho do pacote de pesos, integridade SHA-256 e pico de memória.
3. Executar no Poco e medir tempo, memória, temperatura e estabilidade; comparar com o pipeline atual em conjunto licenciado diverso.
4. Só então adicionar o modelo ao catálogo e à interface de edição generativa, como asset local no APK quando houver licença de redistribuição. Até lá, manter o pipeline atual como única opção e não apresentar modelos incompatíveis como instaláveis.
## 8. AdaptivePhotoNet, receita fotográfica local

O AdaptivePhotoNet é uma rede ONNX que prevê ajustes fotográficos, não um gerador de pixels. O arquivo `Phitran21/AdaptivePhotoNet-6M-ONNX/adaptive_photo_mobile_int8_qdq.onnx` tem 6.640.886 bytes e SHA-256 `ebfd37c2e672e06782be31b80f4eec73f3a4772bcae5d435c208cb297d82a95d`. Pode ser empacotado como asset local após confirmação dos direitos dos pesos e do dataset, validação de tamanho e hash.

### Fluxo implementado
- `DefaultImageAnalyzer` cria uma prévia de análise 224x224 e chama `AdaptivePhotoNetRunner` somente se o modelo estiver instalado. A entrada `image` é RGB, NCHW, float32 em `[0,1]`; `style_id` é int64.
- O estilo é `Portrait` (id 3) quando ML Kit detecta rosto, caso contrário `Natural` (id 0). O ONNX Runtime Android executa na CPU com uma thread. Não se afirma aceleração por GPU ou NPU.
- A receita de 21 valores e as 10 probabilidades de cena são anexadas a `ImageDiagnosis`. O `DecisionEngine` registra `ADAPTIVE_PHOTO_RETOUCH` e evita empilhar sobre a receita as operações globais antigas de tom e cor.
- `AdaptivePhotoRetouchProcessor` aplica exposição, temperatura/matiz, sombras, altas-luzes, contraste, curva tonal, split tone, saturação, vibrance, fade e vinheta ao buffer original em resolução nativa. O modelo não reconstrói os pixels da imagem.
- Se o peso estiver ausente ou a inferência falhar, nenhuma receita é anexada e o pipeline determinístico existente continua ativo. Cenas LowKeyNight intencionais ignoram esta receita.

### Integridade, licença e limitações
- A licença Apache-2.0 foi confirmada no repositório de código oficial associado. O model card do Hugging Face não declara seu próprio campo de licença; antes de redistribuir ou usar comercialmente, confirme se os pesos estão cobertos pelos termos do projeto e verifique os direitos relacionados ao dataset.
- O modelo não está incluído no APK: o repositório do código declara Apache-2.0, mas a licença dos pesos e os direitos do dataset precisam ser confirmados antes da redistribuição. Fotos não saem do Poco.
- A compilação Kotlin passou, mas desempenho, qualidade visual e compatibilidade no Poco X8 Pro ainda precisam de avaliação no aparelho com fotos variadas. Não afirmar qualidade profissional ou superioridade antes dessa avaliação.
