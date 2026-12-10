# Lens Next branch instructions (normative)

This branch, `lens-next/raw-first`, starts the new acquisition-first engine. The legacy code remains only as a baseline and migration reference. **The instructions in this section supersede contradictory legacy pipeline instructions below for all new-engine work.**

Read [Lens Next index](docs/lens-next/README.md), [PRD](docs/lens-next/01-product-requirements.md), [architecture](docs/lens-next/03-architecture.md), [roadmap](docs/lens-next/08-roadmap.md), [TODO](docs/lens-next/TODO.md), and [decisions](docs/lens-next/09-decisions.md) before modifying code. For the relevant workstream read capture, imaging, validation, research and licenses/risk documents.

- Do not change main, shared infrastructure, signing credentials, existing releases, or user data. Owner-approved exception (2026-12-10): automatic public experimental GitHub prereleases from this branch only, after successful unit tests, lint, APK inventory and signature/digest verification, tagged lens-next-ci-<run>-<attempt>; never stable/latest and never overwrite. Lens Next APKs MUST use the existing universal NOUS Bitwarden PKCS12 signer, verified against registered SHA-256/SHA-1 before build and SHA-256 after signing. No runner-generated debug certificate fallback for APK-producing tasks. Remove temporary signing material before artifact upload. The separate application ID remains unchanged. Keep legacy build intact until migration is explicitly approved. Create isolated next debug variant first; new work does not depend on legacy ImageAnalyzer/DecisionEngine/ModelRouter.
- Device independence is mandatory: Poco X8 Pro is a test fixture, not a product requirement. Derive camera IDs, supported sizes/formats, metadata, stream combinations, memory/thermal budgets and compute backends at runtime from public APIs and measured probes. No brand/model-based routing or fixed sensor resolution assumptions. Distinguish advertised, configured and capture-verified support. Optional measured per-sensor calibration may refine but never gate basic operation; unsupported capabilities require explicit fallback. Revalidate on camera/OS/driver change.
- First complete M0, using public Camera2 APIs and physical probe evidence. Do not start neural model integration, whole upstream fork, GPU rewrite or advanced temporal fusion before prerequisite evidence. No private vendor keys, root or unverified RAW formats.
- Use branch-local task IDs and gates. Every task needs actual test results, source provenance, validation and rollback. Document blockers; no invented measurements, no claiming emulator equals physical camera. Production license gate is mandatory; do not copy GPL code or unverified MGC assets.
- Core is RAW-first (single-frame is valid), bounded ownership, CPU reference, selective GPU after parity, same-shutter fallback. Offline and non-generative. Old Zero-DCE/ML directives are historical, not requirements for Lens Next.
- UI/UX, accessibility, Design System, privacy, security, test and context-optimization rules from legacy below remain applicable unless explicitly superseded by the new docs. Read DESIGN.md for UI only; PLAN.md legacy is historical. New documents take precedence over old engine/roadmap sections.

---

## Mandatory NOUS Design System contract

The sole visual source of truth is [Design-System-NOUS](https://github.com/felipeolimadev/Design-System-NOUS). The owner's instruction (2026-12-10) supersedes legacy local palette, typography, optical materials, shapes, motion, icons and components. Read its docs/DESIGN.md, docs/COMPONENTS.md, docs/COMPONENT-CONTRIBUTION.md, docs/CONSUMER-AGENTS.md, docs/VALIDATION.md and actual public Kotlin API at the pinned dependency revision; consult current main for contributions.

- Use NousTheme and shared public tokens/components (NousColors, NousSpacing, NousShapes, NousElevation, NousMotion, themed Material typography, NousIcons where available). Use NousGlassHost/NousGlassSurface and shared material policy where appropriate; no direct Haze configuration or duplicated optical engine. The photo/viewfinder must retain faithful colors, and any new contrast/surface requirement belongs in a shared semantic variant when reusable.
- Search existing public API first; compose or extend an existing shared component when appropriate. If a reusable component or variant is missing, implement it in the Design System repository on a contribution branch, following its normative contribution guide. Include public API, caller-owned state, catalog fixture, real Compose previews, tests, documentation/changelog, accessibility, light/dark, RTL, font scaling, reduced motion/transparency and physical optical validation where relevant. Obtain owner visual approval before merging/releasing visual changes. Do not create local copies of reusable controls.
- Lens owns product-specific compositions (camera preview, capture overlay, histogram content, photo comparison and gallery arrangements), camera/session logic, navigation, persistence and localization. Compose these using shared primitives; no camera business logic in the library. A generic reusable control within them belongs upstream.
- After approved publication, verify the actual successful Design System main publication, Maven metadata and source SHA; synchronize the committed gradle/nous-design-system.lock.json via the established script, then consume com.felipeserver.nous:designsystem at an explicit published version with --refresh-dependencies. Never use vendored components, mavenLocal, composite builds, unpinned versions or stale fallback. If contribution/publication is blocked, record the blocker and proceed with independent engineering; do not silently fork a control.
- Branch-only experimental prerelease policy applies; production/stable publication remains prohibited without approval. Design System contribution and publishing follow that repository's owner-approval rules; this does not authorize stable tags or unrelated changes.
- DESIGN.md in Lens is historical except for compatible product-specific UX constraints. It is not a competing visual system. Read docs/lens-next/10-design-system.md for the integration plan.

## Historical instructions for the legacy variant (do not apply its pipeline mandates to Lens Next)

# AGENTS.md: Guia Mestre para Agentes no NOUS-Camera

## Seleção de executores
- Agentes podem ser usados quando ajudarem a dividir trabalho independente. O agente principal também pode executar tarefas e usar ferramentas diretamente, coordenando a entrega.

Este repositório contém o **NOUS-Camera**, um aplicativo Android nativo de câmera e revelação fotográfica computacional **100% offline**, construído em Kotlin e Jetpack Compose.

Antes de escrever código, criar layouts ou alterar modelos de imagem, leia este documento integralmente e consulte os arquivos de referência do repositório:
- **[DESIGN.md](./DESIGN.md):** Direção estética, tokens semânticos, tipografia, paleta dupla, ergonomia de polegar e matriz dos 7 estados de UI.
- **[PLAN.md](./PLAN.md):** Arquitetura do pipeline em 4 estágios, estratégia de resolução nativa em 8 GB de RAM e roadmap em 6 fases.

---

## 1. Missão e Regras de Ouro do Produto

1. **Aprimoramento Fiel, Não Alucinação:** O objetivo do NOUS-Camera é revelar uma fotografia comum com qualidade óptica e tonal profissional preservando identidade facial, poros reais, textura da lente e composição original. Nunca substitua detalhes reais por reconstrução generativa agressiva no fluxo principal.
2. **Orquestração Guiada por Diagnóstico:** Nunca aplique todos os filtros ou modelos neurais em sequência fixa. Toda imagem passa obrigatoriamente por:
   - `1. ImageAnalyzer` (Níveis A matemático, B facial/máscara e C condicional de contraluz/noite)
   - `2. DecisionEngine` (seleciona apenas etapas comprovadamente necessárias e registra o que foi dispensado)
   - `3. ModelRouter` (executa inferência leve + curvas tonais e cor na resolução nativa)
   - `4. QualityGate` (verifica clipping, matiz de pele e SSIM; reduz intensidade ou reverte etapas que degradem a foto)
3. **Respeito a Fotos Já Boas e Cenas Noturnas:** Se o diagnóstico apontar exposição, cor e contraste equilibrados, ou uma cena noturna/low-key intencional, o motor não deve lavar as sombras nem forçar edições desnecessárias.
4. **Execução 100% Offline e Segura em Memória (Alvo: Poco X8 Pro, 8 GB RAM):**
   - Images, faces, and telemetry are never sent to external servers. Model weights may be bundled in the APK when their license permits redistribution. Bundled assets must be versioned, validated with SHA-256, and documented with source and license; runtime photo analysis and editing stay on-device. Do not require network access to obtain bundled models.
   - **Proibido** passar bitmaps de 12 MP a 48 MP diretamente dentro de redes neurais densas. Execute modelos leves (`Zero-DCE++`, `SCI`) em proxy subamostrado (`384p` a `512p`) para obter mapas suaves de curvas/iluminação e aplique a transformação matemática na resolução nativa (`<= 16 MP` no buffer de trabalho).
   - Modelos pesados (`IC-Light` ~4-5 GB, `Retinexformer` full-res) pertencem exclusivamente à Fase v2 como módulos opcionais desacoplados.

---

## 2. Diretrizes Obrigatórias de UI, UX e Anti-Slop

Para qualquer trabalho de interface, leia **[DESIGN.md](./DESIGN.md)** para a direção criativa (*Optical Rangefinder & Baryta Darkroom*, `Dial: ENERGY 2 / RHYTHM 2 / MOTION 2`) e aplique o filtro **`antislop`** em modo **`during`** (prevenção ativa desde o código inicial + checagem do Delivery Gate antes de entregar).

### Regras Visuais e de Código Compose (`mobile-uiux-pro-max` + `antislop` + `edge-to-edge`)
- **Zero Valores Literais ("Magic Values"):** Proibido usar `Color(0xFF...)`, paddings `.dp` avulsos ou `RoundedCornerShape(...)` soltos dentro das telas. Consuma sempre `MaterialTheme.colorScheme` (via `MaterialExpressiveTheme`), `MaterialTheme.typography`, `MaterialTheme.shapes` e `MaterialTheme.spacing` (`LocalSpacing`).
- **Dois Temas Reais e Funcionais (R-21, R-34):** Todo componente de galeria, folha de diagnóstico e configurações deve funcionar perfeitamente tanto em **Optical Matte Carbon (Escuro)** quanto em **Warm Baryta Paper (Claro)**, com contraste mínimo WCAG 2.2 AA (`>= 4.5:1` para texto normal, `>= 3.0:1` para texto grande e elementos gráficos).
- **Edge-to-Edge Sem Padding Duplicado:** Chame `enableEdgeToEdge()` antes de `setContent` na `Activity`. Propague `innerPadding` do `Scaffold` + `consumeWindowInsets(innerPadding)` nas listas e use `WindowInsets.safeDrawing` nos controles sobrepostos do visor da câmera (`CAM-008`).
- **Ergonomia da Zona do Polegar e Alvos de Toque (`CAM-001`, `CAM-004`):**
  - Todo elemento interativo deve ter área mínima de toque de **`48dp x 48dp`** com espaçamento mínimo de **`8dp`** entre vizinhos.
  - O botão do obturador deve ter pelo menos **`72dp`**, posicionado no centro inferior, com feedback tátil imediato e bloqueio contra duplo disparo durante o salvamento (`CAM-007`).
- **Acessibilidade Completa (`WCAG 2.2 AA` + TalkBack):**
  - Controles compostos (ícone + rótulo/valor) devem usar `Modifier.semantics { mergeDescendants = true }`.
  - O comparador Antes/Depois na `RevealScreen` nunca pode depender exclusivamente do gesto de arrastar a cortina; mantenha sempre o seletor acessível por toque/teclado (`Original | Dividir | Revelada`) e o toque longo para espiar a original.
  - Respeite a escala de redução de movimento do sistema Android, removendo animações não essenciais quando desativadas.
- **Cobertura Obrigatória dos 7 Estados (`UiState` selado):** Toda tela deve implementar explicitamente `Ideal`, `Empty` (primeiro uso, filtro vazio, limpo), `Loading/Processing`, `Error` (com botão de nova tentativa), `Offline` (operação local plena), `Success` (`Snackbar` não bloqueante) e `Permission-Denied` (cartão contextual antes do prompt do SO + cartão com link para Configurações do Android e botão `Importar da galeria` caso negada).
- **Proibições Absolutas de Copy e Estética (`antislop` Hard Gates):**
  - **Proibido** usar o caractere travessão (`—`) em qualquer texto de UI, comentário visível ou documentação gerada (R-02). Use vírgula, ponto, dois-pontos ou parênteses.
  - **Proibido** usar jargões vazios de IA ("AI Powered", "Mágico", "Revolucionário", "Incrível", "Next-Gen", "Seamless") (R-16), gradientes azul-roxo/neon sem função (R-01) ou ícones de brilho/estrelinha/varinha/robô (R-04).
  - **Proibido** inventar números de performance, latência ou estatísticas não medidas (R-17, R-36, R-40), ou criar logotipo definitivo sem aprovação; use o wordmark tipográfico `[NOUS]` até definição oficial (R-23).
  - Tipografia monoespaçada (`JetBrains Mono` com `tnum`) é exclusiva para números tabulares e telemetria óptica (EV, ISO, `%`, `ms`); nunca use em títulos de seção.

---

## 3. Regras de Engenharia: CameraX, OpenCV e Inferência Local

### CameraX (`camerax` skill)
- **APIs Imutáveis:** Sempre reatribua ou encadeie builders fluentes do CameraX/Media3.
- **Configuração de Casos de Uso:**
  - `Preview`: vinculado ao `CameraXViewfinder` / `PreviewView` sem distorcer a proporção real do sensor.
  - `ImageCapture`: configurado para `CAPTURE_MODE_MAXIMIZE_QUALITY` na captura fotográfica real.
  - `ImageAnalysis`: `STRATEGY_KEEP_ONLY_LATEST` em baixa resolução (`640x480`) com throttle (~4 fps) apenas para alimentar o indicador discreto de cena no visor, fechando sempre o `ImageProxy` no bloco `finally`/`use`.
- **Metadados EXIF:** Leia a orientação via `ExifInterface` antes do processamento e copie os metadados originais (data, modelo, distância focal, ISO, exposição) para o JPEG salvo no `MediaStore` (`Pictures/NOUS`).

### Inferência On-Device (`litert-runtime` skill & ONNX Runtime)
- **LiteRT Moderno (`com.google.ai.edge.litert:litert:2.3.0` + `litert-gpu:2.3.0`):**
  - **Proibido** usar a API legada depreciada `org.tensorflow.lite.Interpreter`. Use `CompiledModel`.
  - **Confinamento de Thread Única:** A criação do `CompiledModel`, alocação de buffers, inferência e `close()` devem rodar estritamente no mesmo `CoroutineDispatcher` de thread única (`Dispatchers.Default.limitedParallelism(1)` ou `Executors.newSingleThreadExecutor().asCoroutineDispatcher()`), nunca na Main Thread.
  - **Ciclo de Vida de Buffers e Warm-up:** Aloque `createInputBuffers()` e `createOutputBuffers()` uma única vez, reutilize entre capturas, execute 1 inferência de warm-up no `init` dentro de `try/catch` liberando recursos se falhar, e feche todos os `TensorBuffer` antes de fechar o `CompiledModel`.
  - **Medição Real em GPU:** `model.run()` enfileira trabalho assíncrono na GPU; meça a latência englobando `model.run()` + leitura do buffer de saída (`outputs[0].readFloat()`) juntos.
  - **Hardware MediaTek / Fallback:** Configure `CompiledModel.Options(Accelerator.GPU, Accelerator.CPU)` ou XNNPACK no ONNX Runtime. Nunca presuma que operadores customizados rodarão em `NNAPI` sem validação e fallback automático para CPU.

### Processamento de Imagem e Qualidade (`OpenCV` + `QualityGate`)
- **Espaço de Cor Seguro:** Operações de contraste local (`CLAHE`) devem atuar exclusivamente no canal `L*` do espaço CIE LAB com `clipLimit` conservador (`1.2` a `2.0`), preservando a crominância natural.
- **Proteção de Retratos:** Sempre que `ImageDiagnosis` contiver rostos detectados, aplique `Skin Hue Lock` no `QualityGate` para impedir desvios esverdeados, magentas ou dessaturação acinzentada na pele.
- **Blend Instantâneo na UI:** Mantenha em memória na `RevealScreen` apenas o par `Original` e `Revelada (100%)` (com redimensionamento de preview alinhado à densidade da tela e exportação assíncrona em resolução cheia ao salvar), garantindo 60fps constantes ao arrastar o dial Vernier (`0%..100%`).

---

## 4. Testes, Validação Visual de Previews e Builds Android

### Testes Automatizados
- **Motor de Decisão (`engine/decision`):** Deve ser Kotlin puro na JVM com cobertura extensiva de testes unitários (`JUnit4` com `@RunWith(JUnit4::class)` explícito + asserções `Google Truth` `assertThat(...)`).
- **Fakes em vez de Mocks:** Evite `Mockito` para interfaces complexas como `ImageProxy`, `CameraAnalyzer` ou `ModelRunner`. Implemente `FakeImageAnalyzer` e `FakeEnhancementRunner` determinísticos.

### Validação Visual Obrigatória (`compose-preview-mcp` / `android preview`)
Sempre que criar ou alterar qualquer `@Composable`:
1. Crie `@Preview` cobrindo **ambos os temas** (Escuro Óptico e Papel Baryta Claro) e os **estados relevantes** (Ideal, Vazio, Processando, Permissão Negada, Erro).
2. Renderize e inspecione visualmente usando o MCP **`compose-preview-mcp`** (`find_previews_for_file` + `render_preview` com `observe="png"` e árvore semântica) ou via terminal com a CLI **`android preview`** (`$env:ANDROID_HOME="C:\Users\Felipe CPD\AppData\Local\Android\Sdk"`).
3. Corrija cortes de texto, falta de contraste, sobreposição de insets ou alvos `<48dp` antes de dar a tarefa por concluída. Nunca fabrique ou simule previews Android usando HTML/SVG para fingir que renderizou Compose.

### Fluxo Oficial de Build de APK (GitHub Actions)
- Por orientação do proprietário, o workflow Android APK em `.github/workflows/android-apk.yml` utiliza runners hospedados pelo GitHub (`ubuntu-latest`), sem depender da VM privada.
- A cada push na main, sincronize e registre a versão publicada do Design System, compile o SHA exato com SDK Android 37, execute testes e valide assinatura e SHA-256. Use o artefato privado do workflow para entrega.
- Preserve a chave de assinatura existente; nunca desinstale o app ou limpe seus dados sem autorização. A VM android-vm é opcional para validação local, não um requisito da CI.


---

## 5. Estrutura de Pacotes de Referência

- `com.nous.camera.core.designsystem`: Tema, paletas, tipografia, espaçamento e componentes ópticos reutilizáveis.
- `com.nous.camera.core.model`: Contratos imutáveis (`ImageDiagnosis`, `EnhancementPlan`, `QualityReport`, `PhotoEntry`).
- `com.nous.camera.core.database` & `datastore`: Persistência local Room e preferências DataStore.
- `com.nous.camera.engine.analyzer`: Diagnostico em tres niveis (OpenCV/Math + ML Kit Face/Segmentation + heuristicas de Retrato/Noite); AdaptivePhotoNet pode analisar proxy 224x224 e anexar receita ao diagnostico.
- `com.nous.camera.engine.decision`: Motor determinístico de regras e calibração contínua.
- `com.nous.camera.engine.router`: Executores LiteRT (Zero-DCE++, SCI), AdaptivePhotoNetRunner via ONNX Runtime CPU, aplicacao da receita em resolucao nativa, upsampling de curvas e filtros OpenCV LAB.
- `com.nous.camera.engine.quality`: `QualityGate` anti-degradação (Highlight Guard, Skin Hue Lock, SSIM).
- `com.nous.camera.feature.{camera,reveal,roll,settings}`: Telas Compose, `ViewModel`s com DI via `AppContainer` e estados selados `UiState`.
- `com.nous.camera.navigation`: Grafo tipado `Jetpack Navigation 3` e suporte adaptativo `WindowSizeClass`.


# Mandatory Context Optimization Protocol

Use Context Mode MCP tools whenever available to minimize token consumption without compromising task quality, correctness, or autonomy.

## General rules

- Prefer Context Mode when processing potentially large tool outputs.
- Never load large raw datasets into the conversation when local processing can extract the required information.
- Preserve all relevant technical information, error details, file paths, line numbers, stack traces, and diagnostic evidence.
- Do not sacrifice correctness merely to reduce token consumption.

## Tool routing

### ctx_execute

Prefer this tool for:

- Build and compilation logs.
- Test execution and analysis.
- Large terminal outputs.
- JSON and XML processing.
- Dependency analysis.
- Git history and statistics.
- API responses.
- Large file analysis.
- Codebase statistics.
- Data filtering and aggregation.

Write scripts that process data locally and print only actionable results.

### ctx_batch

Use this tool when multiple independent commands or searches are required. Batch related operations and specify targeted queries to retrieve relevant results.

### ctx_index

Use this tool to index:

- External documentation.
- Large reference files.
- Architecture documents.
- API specifications.
- Large logs.
- Technical research materials.

Avoid indexing secrets, credentials, generated build artifacts, and unnecessary binary files.

### ctx_search

Search indexed information before reading large source documents again.

Retrieve only the sections relevant to the current task. Expand the search whenever the available evidence is insufficient.

## Code editing

Continue using native file editing and patching tools for precise modifications.

Use targeted file reads when exact source code is necessary. Never edit code based solely on incomplete summaries.

## Autonomous execution

Do not interrupt work merely because a Context Mode tool fails. Diagnose the failure, attempt recovery, and fall back to native tools when necessary.

Avoid repeating commands or loading previously processed information unless verification requires it.

## Efficiency monitoring

Use ctx_stats when requested to report Context Mode savings.

The primary objective is to minimize the total tokens required to complete a task successfully, not merely the size of individual tool responses.


## Fluxo Git do Lens
- Por orientação explícita do proprietário, realizar as alterações do Lens diretamente na branch `main`, sem criar branches de trabalho por padrão. Preservar alterações existentes; nunca usar force-push ou publicar releases sem autorização. O fluxo oficial de build usa runners hospedados pelo GitHub.
- Para diagnóstico em aparelho real, consultar `docs/device-diagnostics-lab.md` e solicitar o relatório JSON do Laboratório de diagnóstico antes de calibrar os próximos estágios de fotografia computacional.

## NOUS Design System — Remote Dependency and Mandatory Pre-Build Synchronization

This owner-authorized policy supersedes conflicting legacy design-system dependency and build instructions in this file. Preserve product-specific behavior, approved layouts and signing; GitHub-hosted runners are the default build host.

- Canonical source: https://github.com/felipeolimadev/Design-System-NOUS (main). Read its DESIGN, COMPONENTS, INTEGRATION, COMPONENT-CONTRIBUTION and CONSUMER-AGENTS documentation before UI work.
- The only authorized compiled shared Design System dependency is `com.felipeserver.nous:designsystem` from the private Maven registry `https://maven.pkg.github.com/felipeolimadev/Design-System-NOUS`. Pin an exact published version in the version catalog or equivalent. Never use a local checkout, composite build, includeBuild substitution, mavenLocal, vendored sources, local AAR/JAR or dynamic version for this artifact.
- Before EVERY APK-producing build (debug, release, flavors, test APKs, Android Studio, CLI, VM and CI), authenticate to GitHub, check the current upstream main SHA and its successful publication workflow, inspect authenticated Maven metadata, select the published artifact corresponding to that SHA (development versions use base-dev.run.attempt), update the pinned version BEFORE Gradle configuration, and build with --refresh-dependencies. Verify the resolved version. Do not select versions lexicographically or assume publication succeeded. Stable release builds require the approved stable version and an explicit release-policy decision if it differs from main.
- If publication is pending, retry with a bounded timeout; if failed, investigate and correct when authorized. If the package or credentials are unavailable, block the APK build with a clear diagnostic. No offline or stale-cache fallback. Do not report a successful build without evidence.
- Use global Gradle properties gpr.user/gpr.key or GITHUB_ACTOR/GITHUB_TOKEN with authorized package and repository read access. Never commit or print secrets. Verify cross-repository CI permissions; use an authorized classic PAT with read:packages where needed.
- On the next implementation/build task, audit and migrate existing Gradle wiring, implement a reusable pre-build synchronization script and fail-closed Gradle/CI guard, and test success and failure paths. Preserve GitHub-hosted build and signing rules; synchronize and commit the exact dependency pin before transferring the intended SHA to the build host. Do not claim enforcement is implemented until verified.
- Use shared public components and tokens; keep app-specific logic local. For missing reusable components, delegate to the central Design System repository, follow contribution and visual approval rules, test, push approved changes to main, verify publication, then synchronize the consumer. Never fork shared UI locally.
- Report the resolved package version, upstream SHA, build/test evidence and blockers. Apply this policy to all agents and subagents.

## GitHub Actions APK artifacts

Upload each distributable APK as a single raw `.apk` using `actions/upload-artifact@v7` with `archive: false`. Include run number and attempt in its filename. Keep signing verification, checksums and provenance as a separate ZIP; the checksum must refer to the delivered APK's exact filename. Preserve signing, tests and mandatory remote Design System synchronization. Do not create public releases to deliver CI APKs.

## Automated private APK prereleases

After successful main CI compilation, unit tests and lint, publish the verified signed debug APK in a unique `ci-<run>-<attempt>` GitHub prerelease attached to the exact built commit, with SHA256SUMS.txt, signing.txt and build-info.json. Keep the repository private, use the scoped workflow GITHUB_TOKEN, preserve the raw Actions artifact, and never overwrite existing releases, change signing keys, or mark a CI prerelease as stable/latest. Stable releases remain explicitly owner-approved. This policy supersedes only the earlier prohibition on using Releases for CI APK delivery; public releases remain prohibited.

## FAST delivery (current policy)

FAST publishes the signature-verified APK before unit tests and lint start; validation metadata applies only to the exact APK digest and pinned source. Validated/full keep their pre-publication gates.

## Changelog obrigatório / Mandatory changelog
Before completing any task, including subagent work, append a Portuguese, user-facing, factual entry to root CHANGELOG.md, after <!-- NOUS-CHANGELOG-ENTRIES -->. Format: `- [unique-id] [exact-branch] **Correções:** Description`. Categories: Novidades, Melhorias, Correções, Design, Desempenho, Problemas conhecidos. Keep entries append-only; never invent changes or test outcomes, include secrets or personal data, or silently rewrite published notes. Add a separate `Changelog: unique-id` commit-message trailer for each entry actually covered by that commit. The CI generator compares published and built SHAs, groups new entries by category, and lists unlinked commits as fallback. No AI API in CI. Never create a branch without explicit owner authorization.
