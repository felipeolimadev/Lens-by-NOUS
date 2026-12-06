# DESIGN.md: Sistema Visual e Direção de Interface do NOUS-Camera

## 1. Design Read e Dials de Liveliness

> Reading this as: Native Android Computational Camera and Darkroom App for photography-minded mobile users, in an Optical Rangefinder and Baryta Darkroom visual language, dial ENERGY 2 / RHYTHM 2 / MOTION 2.

- **Dial:** `ENERGY 2 / RHYTHM 2 / MOTION 2`
- **Conceito Central ("Câmara Escura e Instrumento Óptico"):** O nome **NOUS** remete a percepção e discernimento. Em vez de parecer um aplicativo de filtros artificiais com gradientes neon ou ícones de estrelas, o NOUS-Camera se comporta visualmente como o visor de uma câmera telêmetro mecânica moderna combinada a uma mesa de ampliação fotográfica. A interface recua para que a fotografia seja o único elemento cromático dominante na tela.
- **Placeholder de Marca (R-23):** Até que um logotipo vetorial definitivo seja definido pelo proprietário do produto, a marca deve ser exibida exclusivamente como wordmark tipográfico honesto `[NOUS]` em caixa-alta com tracking moderado (`+0.08em`), sem inventar símbolos finais não aprovados.

---

## 2. Justificativa de Uma Linha por Decisão Visual (Regra R-31)

- **Paleta Carbono Óptico + Papel Baryta:** O fundo escuro neutro no visor e na revelação evita a ilusão de contraste simultâneo na avaliação de cores e sombras (padrão ISO 3664 de sala escura), enquanto o modo claro Papel Baryta oferece leitura confortável na galeria e ajustes sob luz solar.
- **Acento Único Âmbar Fósforo (`#E5A93C` / `#8A5A00`):** Inspirado nas gravações em laca âmbar dos anéis de abertura de lentes clássicas, destaca o único controle ativo na tela mantendo legibilidade noturna sem ofuscar a visão periférica.
- **Tipografia Dupla (`Plus Jakarta Sans` + `JetBrains Mono` tabular):** `Plus Jakarta Sans` garante leitura limpa em rótulos e estados mobile, enquanto `JetBrains Mono` com dígitos tabulares (`tnum`) impede que valores dinâmicos de exposição, porcentagem e tempo de inferência pulem horizontalmente.
- **Escala de Raios Diferenciada (M3 Expressive):** O visor e as miniaturas fotográficas usam cantos precisos (`4dp` a `8dp`) para preservar os cantos reais do sensor sem recortar a composição, enquanto controles táteis de toque usam raios ergonômicos (`16dp` a circular no obturador).
- **Motivo Visual Repetido (Escala Vernier e Cantoneiras de Enquadramento):** Pequenas marcas de régua óptica (ticks de `1dp`) no controle de intensidade e cantoneiras discretas no quadro criam assinatura visual própria reconhecível mesmo sem logotipo.
- **Ícones Geométricos de Precisão Óptica:** Ícones representam exclusivamente funções fotográficas reais (obturador, diafragma, flash, inversão de lente, histograma, cortina de divisão), proibindo ícones genéricos de varinha, faísca ou robô.
- **Layout Guiado pela Zona do Polegar:** Toda ação primária de captura, comparação e salvamento fica concentrada no terço inferior da tela com alvos mínimos de `48dp` (`72dp` no obturador), permitindo operação firme com uma só mão.

---

## 3. Paleta Semântica e Tokens de Cor (WCAG 2.2 AA Verificado)

Nenhum componente Compose pode usar valores hexadecimais literais (`Color(0xFF...)`). Todos os componentes consomem `MaterialTheme.colorScheme` e `LocalOpticalColors`.

### Tema Escuro: "Optical Matte Carbon" (Padrão no Visor e Sala de Revelação)
- `surface` / Chassi Principal: `#0B0C0E`
- `surfaceContainer` / Bandeja de Controles: `#14171C`
- `surfaceContainerHigh` / Cartão de Diagnóstico: `#1D2129`
- `outlineVariant` / Linhas de Escala e Divisores: `#2D3340`
- `onSurface` / Texto Primário (Prata Selênio): `#ECEFF4` (Contraste `17.2:1` sobre `#0B0C0E`)
- `onSurfaceVariant` / Texto Secundário: `#9CA5B4` (Contraste `7.3:1` sobre `#0B0C0E`)
- `primary` / Âmbar Fósforo: `#E5A93C` (Contraste `9.4:1` sobre `#0B0C0E`)
- `onPrimary` / Texto sobre Botão Âmbar: `#191204` (Contraste `9.8:1` sobre `#E5A93C`)
- `error` / Alerta de Clipping ou Falha: `#F28B82` (Contraste `8.1:1` sobre `#0B0C0E`, sempre acompanhado de ícone triangular)
- `tertiary` / Validação Óptica Aprovada: `#7CC998` (Contraste `9.6:1` sobre `#0B0C0E`, sempre acompanhado de ícone de verificação)

### Tema Claro: "Warm Baryta Paper" (Disponível na Galeria, Ajustes e Alternância Manual)
- `surface` / Papel Fibra Quente: `#F6F4EF`
- `surfaceContainer` / Bandeja de Controles: `#EAE6DD`
- `surfaceContainerHigh` / Cartão Elevado: `#DFD9CE`
- `outlineVariant` / Fios e Marcas: `#C5BEB0`
- `onSurface` / Nanquim Fotográfico: `#16181D` (Contraste `15.6:1` sobre `#F6F4EF`)
- `onSurfaceVariant` / Grafite Técnico: `#4A505C` (Contraste `7.4:1` sobre `#F6F4EF`)
- `primary` / Latão Oxidado: `#8A5A00` (Contraste `5.8:1` sobre `#F6F4EF`)
- `onPrimary` / Texto sobre Botão Primário: `#FFFDF9` (Contraste `5.9:1` sobre `#8A5A00`)
- `error` / Alerta: `#B3261E` (Contraste `6.4:1` sobre `#F6F4EF`)
- `tertiary` / Validação Aprovada: `#1E6B3E` (Contraste `6.2:1` sobre `#F6F4EF`)

> **Regra de Tema (R-21 e R-34):** O app entrega alternância funcional entre `Escuro Óptico`, `Papel Baryta Claro` e `Seguir Sistema`. O visor da câmera mantém moldura escura translúcida sobre o preview óptico por exigência física de leitura de cena, mas todos os painéis, galeria e configurações funcionam integralmente nos dois temas.

---

## 4. Tipografia, Espaçamento e Formas (Tokens Compose)

### Escala Tipográfica
- **Títulos e Interface (`Plus Jakarta Sans`):**
  - `headlineSmall`: `24sp` / linha `32sp`, peso `600` (Cabeçalhos de Galeria e Permissões)
  - `titleMedium`: `16sp` / linha `24sp`, peso `600` (Título de tela, cabeçalho de cartão de diagnóstico)
  - `bodyLarge`: `16sp` / linha `24sp`, peso `400` (Explicações humanas do diagnóstico e estados vazios)
  - `labelLarge`: `14sp` / linha `20sp`, peso `600` (Rótulos de botões de ação específica)
- **Telemetria Óptica (`JetBrains Mono`, `fontFeatureSettings = "tnum"`):**
  - `telemetryMedium`: `13sp` / linha `18sp`, peso `500` (Leitura EV, percentual do dial Vernier `0%..100%`, tempo real medido em `ms`)
  - `telemetrySmall`: `11sp` / linha `16sp`, peso `500` (Marcadores de histograma e metadados EXIF reais: ISO, velocidade do obturador, abertura)
  - **Restrição R-06:** Nunca utilizar fonte monoespaçada em títulos grandes ou cabeçalhos em caixa-alta com espaçamento exagerado.

### Escala de Espaçamento (`LocalSpacing` via `CompositionLocal`)
- `s1 = 4.dp` (micro-gap interno entre ícone e valor tabular)
- `s2 = 8.dp` (distância mínima obrigatória entre alvos de toque adjacentes)
- `s3 = 12.dp` (padding vertical de chips e linhas compactas)
- `s4 = 16.dp` (margem lateral padrão em telas compactas `<600dp`)
- `s6 = 24.dp` (respiro estrutural entre canvas fotográfico e controles de revelação)
- `s8 = 32.dp` (margens de estados vazios e cartões de permissão)

### Escala de Formas (R-11: Variação Deliberada, Proibido Tudo em Pílula)
- **Quadro Fotográfico e Miniaturas da Galeria:** `4.dp` (`extraSmall`) para respeitar as bordas da composição fotográfica.
- **Cartões de Diagnóstico e Folhas Inferiores (`ModalBottomSheet`):** `16.dp` (`large`) no topo.
- **Botões Primários e Secundários:** `12.dp` (`medium`), formato retangular tátil firme.
- **Anel do Obturador:** Circular (`50%`), único elemento puramente circular da barra principal para foco visual imediato.

### Movimento (`MaterialExpressiveTheme.motionScheme` + Acessibilidade)
- **Molas Espaciais (`fastSpatialSpec`):** Abertura da gaveta de diagnóstico, movimento da cortina Antes/Depois ao tocar em um modo e compressão física do anel do obturador (`scale 0.92f`).
- **Molas de Efeito (`defaultEffectsSpec`):** Transição suave de opacidade entre frame original e aprimorado.
- **Redução de Movimento (R-39):** Respeita a escala de animação do sistema Android (`Settings.Global.ANIMATOR_DURATION_SCALE == 0f`); quando ativa, desativa varreduras de processamento e substitui transições elásticas por trocas diretas instantâneas.

---

## 5. Arquitetura das 4 Telas e Ergonomia Mobile

### Tela 1: Visor Óptico (`CameraScreen`)
- **Ponto Focal Único:** O quadro vivo da cena em tela cheia (`enableEdgeToEdge()`) com o obturador de anel duplo centralizado na zona natural do polegar.
- **Barra Superior (respeitando `WindowInsets.safeDrawing`):**
  1. Botão de ciclo de Flash (`Flash Auto`, `Flash Ligado`, `Flash Desligado`) com ícone + estado acessível.
  2. Indicador discreto de leitura de cena em tempo real (atualizado a 4 fps pela análise leve Nível A/B: ex. `Luz equilibrada`, `Contraluz no rosto`, `Baixa luz`). Sem pílulas brilhantes ou selos decorativos.
  3. Acesso a `Preferências` (`48dp x 48dp`).
- **Quadro Central:**
  - Toque simples define foco e medição com colchetes ópticos de `1dp` e controle vertical rápido de compensação de exposição.
  - Quando rostos são detectados, exibe cantoneiras sutis de `1dp` em prata translúcida, sem caixas amarelas agressivas.
- **Doca Inferior do Polegar (`CAM-001`, `CAM-004`, `CAM-007`):**
  - Esquerda (`52dp`): Miniatura da última foto salva + atalho `Importar da Galeria` (via Android `PickVisualMedia`, sem exigir permissão ampla de arquivos).
  - Centro (`72dp`): **Obturador de Anel Duplo** em Prata Selênio com filete interno Âmbar Fósforo; emite feedback tátil imediato (`HapticFeedbackType.Confirm`) e trava segundo clique enquanto o frame é capturado.
  - Direita (`52dp`): **Alternar Câmera** (Traseira / Frontal) com rotação discreta e anúncio via TalkBack.
- **Miniatura da rota Auto:** a miniatura de `52dp` mostra a captura mais recente. Enquanto o processamento está pendente, identifica a imagem de origem; após salvar, pode exibir a saída final. Tocar abre a origem original na Sala de Revelação. Estados de fila, processamento, fallback e erro devem ser anunciados sem ocultar a miniatura nem sugerir que houve uma alteração quando a candidata foi rejeitada.

### Tela 2: Sala de Revelação (`RevealScreen`)
Aberta imediatamente após capturar uma foto ou escolher uma imagem da galeria.
- **Ponto Focal Único:** A fotografia em resolução nativa ocupando a maior área útil possível acima da doca inferior.
- **Comparador Duplo Acessível (`Cortina Óptica` + `Alternador de Modo`):**
  - Permite deslizar a linha divisória vertical (`Original` à esquerda, `Revelada` à direita) diretamente sobre a foto.
  - Inclui controle segmentado visível e navegável por teclado/TalkBack (`Original` | `Dividir` | `Revelada`) + gesto de manter pressionado em qualquer ponto para ver a original instantaneamente (atende `WCAG 2.2 AA dragging-alternative`).
- **Tira de Telemetria do Diagnóstico (Expansível):**
  - Mostra em uma linha clara o que o `Decision Engine` realmente encontrou e aplicou (ex.: `Sombras recuperadas · Rosto iluminado · Contraste LAB`) e, ao expandir, lista também o que foi **dispensado com motivo** (ex.: `Nitidez original preservada: foco nítido detectado`).
  - Se a foto já estiver tecnicamente equilibrada na captura, exibe honestamente: `Luz e cores originais equilibradas. Nenhum ajuste aplicado.`
- **Dial Vernier de Intensidade (`0%` a `100%`):**
  - Escala graduada com marcas táteis a cada `5%`, ponto de calibração padrão em `100%` (resultado validado pelo Quality Gate) e interpolação em tempo real a 60fps entre o buffer original e o buffer aprimorado.
- **Ações da Doca Inferior (`CAM-003`, CTAs Específicos R-15):**
  - Secundário: `Descartar foto` (ou `Escolher outra` se veio da galeria).
  - Primário: `Salvar na galeria` (exporta JPEG de alta qualidade com EXIF preservado e exibe `Snackbar` não bloqueante com ação `Desfazer` ou `Abrir no Rolo`).

### Tela 3: Rolo NOUS (`RollScreen`)
- Grade virtualizada (`LazyVerticalGrid` com `key` estável) exibindo fotos capturadas/reveladas no app.
- Filtros funcionais reais baseados nos metadados locais Room: `Todas`, `Retratos`, `Baixa Luz`, `Importadas`.
- **Layout Adaptativo (`WindowSizeClass`):** Em celulares (`<600dp`), coluna/grade simples; em dobráveis abertos e tablets (`>=840dp`), promove automaticamente para dois painéis (`NavigableListDetailPaneScaffold`: grade à esquerda + Sala de Revelação à direita) e `NavigationRail`.

### Tela 4: Calibração e Hardware (`SettingsScreen`)
- Seleção de Tema (`Escuro Óptico`, `Papel Baryta Claro`, `Seguir Sistema`).
- Modo de Arquivo (`Salvar apenas versão revelada` ou `Manter cópia original + revelada`).
- Intensidade Inicial Padrão (`Suave 70%`, `Calibrada 100%`).
- Painel de Transparência de Hardware Local: exibe apenas dados reais medidos em runtime no aparelho (modelo do SoC/dispositivo, delegação ativa `LiteRT GPU` ou `CPU XNNPACK`, tempo médio real da última execução, ou `Ainda não medido` antes da primeira foto, respeitando R-17 e R-40).

---

## 6. Matriz Obrigatória dos 7 Estados de UI (R-27 e `mobile-uiux-pro-max`)

Toda tela orientada a dados ou hardware implementa um `sealed interface UiState` explícito cobrindo:

1. **Ideal (Carregado):** Visor ativo a 60fps; Sala de Revelação com comparador e dial Vernier; Rolo NOUS com grade virtualizada.
2. **Vazio (3 variantes distintas no Rolo NOUS):**
   - *Primeiro uso:* Moldura óptica tracejada + `Nenhuma fotografia revelada ainda` + botões `Abrir câmera` e `Importar foto da galeria`.
   - *Filtro sem resultados:* `Nenhuma foto encontrada neste filtro` + botão `Limpar filtro`.
   - *Histórico limpo pelo usuário:* Confirmação clara com atalho para capturar nova foto.
3. **Carregando / Processando:**
   - *Visor inicializando:* Moldura escura com dimensões reservadas e rótulo `Iniciando sensor óptico...`.
   - *Revelação em andamento:* Mostra a foto original capturada imediatamente (zero tela preta ou spinner bloqueante solto) com barra fina de etapa real (`1/3 Analisando exposição e rosto`, `2/3 Ajustando curvas tonais`, `3/3 Verificando fidelidade`).
   - *Galeria carregando:* Esqueleto geométrico com a proporção exata das miniaturas (`aspectRatio(3f / 4f)`).
4. **Erro Recuperável:**
   - Falha de câmera em uso por outro app (`CAM-010`), imagem corrompida na importação ou fallback de acelerador GPU para CPU com mensagem clara em linguagem humana e botão `Tentar novamente`.
5. **Offline (100% Funcional):**
   - Como o NOUS-Camera opera integralmente offline, a ausência de rede nunca bloqueia nenhuma função; na tela de Calibração há indicação explícita `Processamento 100% local: nenhuma foto sai deste aparelho`.
6. **Sucesso:**
   - `Snackbar` discreto respeitando `WindowInsets` (`Foto salva em Imagens/NOUS` + botão `Ver foto`) acompanhado de pulso tátil de confirmação.
7. **Permissão Negada (`CAM-002` e `CAM-006`):**
   - *Antes do prompt do Android:* Cartão contextual explicando `O NOUS-Camera usa a câmera para capturar fotos e analisar a luz localmente no aparelho` com botão `Permitir acesso à câmera`.
   - *Negação permanente:* Cartão claro (nunca tela preta!) com botão `Abrir configurações do Android` **e** botão alternativo imediato `Importar foto da galeria`, garantindo que o app continue útil mesmo sem câmera.
