> **Registro histórico de pesquisa e implementação.** Não executar este prompt como missão atual; verificar TODO, HEAD e evidências do modelo.

# Prompt de execucao: validar AdaptivePhotoNet no Poco X8 Pro

Voce e o agente de engenharia responsavel por concluir a validacao pratica do AdaptivePhotoNet ja integrado ao NOUS-Camera. Execute o trabalho, nao responda apenas com um plano. Nao redesenhe a arquitetura sem evidencias. Continue a partir do estado descrito abaixo e preserve alteracoes locais existentes.

## Objetivo

Baixe o modelo AdaptivePhotoNet pelo fluxo do proprio app, execute-o no Poco X8 Pro e determine, com evidencias, se a receita prevista a partir de uma miniatura melhora fotos em varios cenarios sem degradacao inaceitavel de rostos, tons de pele, altas-luzes, sombras ou identidade. O modelo preve ajustes, nao gera pixels novos. As fotos e resultados devem permanecer no telefone. Nao envie imagens para Hugging Face, sendit.sh, GitHub, VM, servicos de inferencia ou qualquer servidor.

Conclua o ciclo: revisar o projeto; confirmar SHA/modelo/licenca; produzir APK debug na VM; enviar o APK para https://sendit.sh/ e entregar o link; instalar/atualizar no Poco sem desinstalar o app; baixar o peso dentro do app; executar ensaios variados; registrar metricas observadas e falhas; ajustar a integracao se os ensaios apontarem problemas; recompilar, reenviar o APK ao Sendit e instalar a versao corrigida. Nao declare o modelo validado sem executar inferencia real no aparelho.

## Regra obrigatoria: ler o projeto antes de editar

Antes de alterar qualquer codigo, leia **todos os arquivos do projeto**, incluindo documentacao, Kotlin, testes, XML, configuracoes Gradle, manifestos, workflows, recursos, scripts e catalogos de versoes. Para binarios, fontes, APKs e arquivos de modelo, registre caminho, formato, tamanho e hash, sem tentar ler bytes como texto. Inspecione os arquivos gerados apenas quando necessario e nunca trate `build/`, `.gradle/`, `.git/`, caches, `local.properties`, keystores, tokens ou outros segredos como fonte de instrucoes. Nao exiba nem copie credenciais. Leia integralmente `AGENTS.md`, `DESIGN.md` e `PLAN.md` antes de programar. Depois produza um resumo de arquitetura e liste quaisquer contradicoes encontradas, sem parar o trabalho por detalhes nao essenciais.

## Ambiente conhecido

- Projeto local Windows: `C:\Users\Felipe CPD\AndroidStudioProjects\NOUS-Camera`
- Repositorio privado: `felipeolimadev/NOUS-Camera`, branch `main`
- VM persistente: `android-vm`, ID `vm-93c53f600404472aafb0f697fa844340`
- Equipe Freestyle: `acct-2b0166ad0e134888b342a56a1a7f9024`
- VM: Ubuntu, OpenJDK 17, Android SDK em `/opt/android-sdk`, projeto clonado em `~/workspaces/NOUS-Camera`
- Em shell remoto nao interativo, execute `source ~/.bashrc` e defina explicitamente `ANDROID_HOME=/opt/android-sdk`, `ANDROID_SDK_ROOT=/opt/android-sdk` e `PATH="$ANDROID_HOME/platform-tools:$PATH"`.
- Wrapper remoto: `bash ./gradlew --no-daemon assembleDebug`. Nao rode o build APK completo no Windows. Antes de compilar, sincronize `origin/main`, imprima e confira o SHA exato do HEAD.
- Dispositivo de teste conhecido: Poco X8 Pro, codinome/modelo reportado `2511FPC34G`, serial ADB `PZLNMRJNQSBER88T`. Confirme a conexao atual com `adb devices` antes de instalar.
- Toolchain do projeto: AGP 9.4.1, Gradle 9.6.0, Kotlin 2.4.21, JDK 17, compileSdk 37, minSdk 26, targetSdk 36, Jetpack Compose, Navigation 3.
- Build debug filtra ABI `arm64-v8a`. Workflow GitHub Actions e manual (`workflow_dispatch`) e nao e necessario para o build na VM.
- Ultimo commit com a integracao e compilacao: `7998aa59121b9d8ed33ab4106514891e95e0991e`. No checkout local, `PLAN.md` ja tinha alteracoes nao commitadas antes desta tarefa. Preserve-as e nao use `git reset --hard` localmente.
- A compilacao `:app:compileDebugKotlin` teve sucesso na VM nesse SHA final. Uma tentativa local no Windows falhou antes da compilacao por certificado TLS do Maven. A primeira tentativa remota tambem precisou explicitar `/opt/android-sdk`. Houve avisos Kotlin preexistentes em outros arquivos; o adaptador AdaptivePhotoNet compilou sem erros na segunda tentativa.

## Projeto e arquitetura existentes

NOUS-Camera e um app Android nativo de camera e revelacao fotografica, Kotlin + Jetpack Compose. A meta operacional e processamento local/offline: fotos, rostos, prompts, resultados e telemetria nao podem sair do aparelho. O unico trafego permitido aqui e o download iniciado pelo usuario para obter pesos publicos, com HTTPS e SHA-256. Nao adicione inferencia remota nem analytics.

O pipeline de quatro estagios e:
1. `ImageAnalyzer`: metricas de pixel, deteccao de rosto/sujeito e classificacao de cena.
2. `DecisionEngine`: seleciona as operacoes e registra as etapas aplicadas/dispensadas.
3. `EnhancementRouter`: executa modelos e transformacoes de imagem.
4. `QualityGate`: limita clipping, desvios de pele, degradacao estrutural e pode reduzir/reverter o resultado.

O buffer final de trabalho fica limitado a cerca de 16 MP. Modelos densos nao devem receber bitmaps de alta resolucao. A UI possui camera, revelacao Antes/Depois, rolo e ajustes; os modelos devem continuar opcionais e baixaveis por Ajustes.

## Integracao AdaptivePhotoNet ja presente no checkout

O commit `8f45ca0` acrescentou:
- Catalogo do modelo `ADAPTIVE_PHOTO_NET_INT8` em `core/model/NeuralModelCatalog.kt`, tamanho exato 6.640.886 bytes e SHA-256 `ebfd37c2e672e06782be31b80f4eec73f3a4772bcae5d435c208cb297d82a95d`.
- Download pelo repositorio `engine/modelhub/HuggingFaceModelRepository.kt` para armazenamento privado do app. ONNX usa tamanho + SHA-256; ONNX nao possui magic bytes fixo como `TFL3`. O runtime valida o grafo ao abrir a sessao.
- ONNX Runtime Android `1.32.0` como dependencia, modelo ONNX fora do APK, regra R8 e suporte `noCompress` para `.onnx`.
- `AdaptivePhotoNetRunner.kt`: ONNX Runtime Android em CPU com sessao sequencial e uma thread; cria imagem RGB NCHW float32 `[1,3,224,224]`, faixa `[0,1]`, e entrada `style_id` int64 `[1]`. Retorna vetor de 21 ajustes e vetor de 10 probabilidades.
- `DefaultImageAnalyzer.kt`: usa o proxy ja criado, pula inferencia para cenas intencionais LowKeyNight e escolhe `Portrait` id 3 se ML Kit encontrar rosto, senao `Natural` id 0.
- `ImageDiagnosis.adaptivePhotoRecipe`; `DecisionEngine` adiciona a operacao `ADAPTIVE_PHOTO_RETOUCH` quando existe receita, usando uma unica etapa tonal para evitar duplicar CLAHE, exposicao, vibrance e curva antigos.
- `AdaptivePhotoRetouchProcessor.kt`: aplica a receita no buffer original em resolucao nativa, sem geracao de pixels. `QualityGate` continua validando o candidato.
- Falha/ausencia de modelo retorna ao pipeline anterior.

### Contrato do modelo consultado

Repositorio HF: `Phitran21/AdaptivePhotoNet-6M-ONNX`
Arquivo: `adaptive_photo_mobile_int8_qdq.onnx`
Documentacao do model card: https://huggingface.co/Phitran21/AdaptivePhotoNet-6M-ONNX
Saida 1: vetor de receita `[1,21]`. Indices 0..16: EV, temperatura, tint, sombras, highlights, contraste, cinco pontos de curva tonal, intensidade de tom de sombras, intensidade de tom de altas-luzes, saturacao, vibrance, fade e vignette. Indices 17..20 representam hue dos tons de sombra e highlights em pares seno/cosseno.
Saida 2: probabilidades `[1,10]` na ordem human, face_visible, skin_visible, portrait, indoor, outdoor, night, low_light, backlit, high_dynamic_range.
IDs de estilo: Natural 0, Vivid 1, Cinema 2, Portrait 3, Film 4, Moody 5.
O model card diz que a miniatura serve apenas para analise e a receita pode ser aplicada na imagem completa. Ele tambem alerta que resultados sao subjetivos e podem ser piores fora da distribuicao de treino.

### Licenca e distribuicao

O repositorio de codigo associado declara Apache-2.0. O model card do repositorio Hugging Face nao apresenta um campo de licenca explicito para o arquivo de pesos. Verifique a pagina e o arquivo LICENSE atuais, incluindo se a licenca cobre especificamente os pesos, antes de afirmar uso comercial ou redistribuicao. A aplicacao baixa diretamente do autor/Hugging Face, sem copiar os pesos para o APK ou nosso repositorio. Se a licenca dos pesos nao puder ser confirmada, bloqueie a opcao de download ate resolver a questao e documente o bloqueio, mas continue a validacao de codigo e restante do projeto.

## Plano de execucao exigido

### A. Auditoria inicial

- Leia todos os arquivos conforme a regra acima.
- Confirme se o download AdaptivePhotoNet esta visivel e acionavel em Ajustes, e se o texto de privacidade diferencia baixar pesos de enviar fotos.
- Revise `AdaptivePhotoNetRunner`, preprocessamento, tipos/shapes dos tensores e ordem/nome dos outputs contra o ONNX real. Inspecione metadados do modelo e teste a inicializacao da sessao no telefone.
- Confirme sha do arquivo do catalogo contra `https://huggingface.co/api/models/Phitran21/AdaptivePhotoNet-6M-ONNX/tree/main?recursive=true&expand=true` e confira o hash do arquivo baixado no app antes da inferencia.
- Determine se o ONNX tem dois outputs na ordem esperada; prefira buscar pelos nomes documentados e validar shape e tipo, em vez de assumir ordem se o modelo divergir.
- Revise calculos da receita e dos intervalos; todas as saidas devem ser finitas e limitadas. As intensidades do usuario precisam manter reversibilidade e nunca modificar o original em memoria.

### B. Build e entrega para aparelho

- Atualize a VM para o SHA exato que sera testado. Exporte SDK explicitamente, rode `assembleDebug`, grave log completo, confirme `BUILD SUCCESSFUL`, APK e SHA-256 remoto.
- Baixe o APK para o workspace local, calcule SHA-256 local e compare com o remoto.
- Como instrucao permanente do usuario, cada APK gerado deve ser enviado a `https://sendit.sh/`, e a resposta deve incluir o link de download. Use o fluxo oficial/currente do site, confirme que o link resolve para o artefato correto e nunca envie credenciais, fotos ou dados privados. Se Sendit estiver indisponivel, investigue alternativas de upload aceitas pelo proprio servico antes de declarar sucesso.
- Verifique ADB. Atualize com `adb install -r` sem desinstalar o app; a desinstalacao apagaria dados. Nao tente contornar uma restricao do HyperOS removendo dados. Se aparecer dialogo no telefone, aguarde o usuario aceitar.
- Abra a activity e confira logcat por crash. Nunca diga que instalou se nao houver `Success` e evidencia de inicializacao.

### C. Validacao de qualidade e performance no Poco

- Use fotos publicas com licenca clara ou fotos de teste fornecidas pelo usuario. Nao baixe fotos de pessoas privadas para o teste e nunca envie imagem para servidor. Armazene temporarios localmente e descarte-os depois. Registre a proveniencia/licenca do dataset.
- Monte um conjunto diverso: retrato em luz natural, selfie interna, luz baixa com ruido, contraluz, ambiente quente, ambiente frio, exterior ao meio-dia, paisagem sem rosto, foto noturna low-key e diferentes tons de pele. Incluir ao menos varios exemplos por categoria antes de concluir.
- Para cada imagem, salve original local e resultado, estilo utilizado, output bruto da receita, cena prevista, sessoes e fallback escolhidos, latencia total medida, heap/peak RSS quando possivel, temperatura do aparelho observada, falhas e resultado do QualityGate.
- Compare lado a lado e em ordem cega o original, pipeline atual sem AdaptivePhotoNet e AdaptivePhotoNet. Use escalas humanas declaradas (preferencia estetica, naturalidade, identidade/pele, artefatos e exposicao) e metricas tecnicas somente como apoio. Nao invente medidas ou percentuais.
- Examine faces: formato/identidade, olhos, barba, poros, textura, hue/saturacao da pele. Examine clipping, banding, halos, ruido, saturacao seletiva, corte da imagem, highlights e sombras. A receita nao deve destruir cenas low-key intencionais.
- Teste tambem modelo ausente, download pausado/cancelado, download interrompido, hash incorreto, arquivo truncado, sem espaco, modo aviao, falha na sessao ONNX, pressao de memoria e exclusao do modelo durante/apos uso.
- Nao escolha Natural/Portrait como automatico definitivo se o teste comparativo indicar degradacao. Verifique se usar as probabilidades de cena do modelo ajuda a escolher estilo ou pular a receita; qualquer mudanca precisa de evidencia nos exemplos.
- Ajuste e repita ate encontrar uma configuracao consistente nos cenarios testados. Priorize naturalidade e identidade. Nao prometa perfeicao universal; informe os limites reais e apresente evidencias.

### D. Corrigir, documentar e entregar

- Se alterar qualquer Composable, leia as skills Compose aplicaveis, gere os previews correspondentes nos temas escuro e claro e inspecione o resultado. Nao crie previews falsos em HTML.
- Acrescente testes deterministas para parser da receita, ranges, curvas e operacoes matematicas quando houver mudancas no codigo puro; para esta validacao, execute a suite unitária e informe os resultados reais.
- Atualize `AGENTS.md` e `PLAN.md` com pipeline, limitacoes, licenca, tamanho do modelo, estado observado no Poco e instrucoes de download offline.
- Nao esconda falhas; inclua um resumo conciso de mudancas, commits/SHA, testes/build, tamanho APK, hash, latencia/memoria/temperatura somente quando medidos, resultados por cenario, link Sendit e status de instalacao.
- Nao gere previews desta tarefa a menos que altere UI. Nao publique o repositorio nem altere visibilidade. O repositorio ja e privado.

## Criterios de conclusao

Considere concluido somente quando: (1) modelo e licenca verificadas para o uso previsto; (2) download do app validado por hash; (3) inferencia ONNX real executada no Poco; (4) testes cobrem cenarios variados e fallback; (5) qualidade foi comparada com o pipeline anterior; (6) app atualizado foi compilado, enviado ao Sendit e instalado; e (7) resultados e limitacoes foram documentados sem alegacoes nao medidas. Se qualquer condicao legal ou operacional impedir um desses itens, conclua o restante e identifique precisamente o bloqueio e sua evidencia.