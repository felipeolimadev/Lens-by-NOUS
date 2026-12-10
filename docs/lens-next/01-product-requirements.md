# PRD: Lens Next

## Visão
Câmera Android offline, point-and-shoot, com resultado natural e consistente. A ambição é superar a câmera nativa do iPhone em cenários de fotografia estática definidos e verificáveis, especialmente textura natural, ruído, HDR, movimento, cor e baixa luz. Não prometer superioridade universal: óptica, sensor, estabilização, HAL, ISP proprietário e disponibilidade de streams variam. Vídeo e equivalência a todas as lentes do iPhone não fazem parte do MVP.

## Usuário e produto
- Abrir, enquadrar, tocar no obturador, receber uma fotografia confiável. Sem ajustar modelos, ISO ou pipeline para cada cena.
- Interface NOUS Compose com temas claro/escuro, acessibilidade, 48dp de toque, feedback imediato, preview sem distorção, orientação correta, retorno rápido ao visor.
- Auto é o padrão. Night, RAW/DNG e Pro são extensões explícitas posteriores. Não mostrar controles que não funcionam no sensor. HDR automático só quando evidência justificar.
- Sem embelezamento, geração de texturas, substituição facial ou recolorir iluminação artística por padrão. Rosto e movimento podem informar exposição e fusão; não inventar detalhe.
- Offline integral; sem conta, envio de fotos, dependência de pesos remotos ou serviços externos. Diagnóstico exportável apenas por ação do usuário, metadados redigidos.

## Escopo
MVP: lente principal traseira, JPEG SDR, captura Camera2 funcional, RAW16 quando exposto pelo HAL, single-frame RAW, burst limitado, deghost, correção óptica/calibração, tone mapping estável, fallback OEM JPEG/YUV/extension. Priorizar Poco X8 Pro; depois ao menos um aparelho Adreno e outro Mali. Frente e lentes adicionais somente após estabilidade. Não usar root, vendor bypass, serviços privados ou chaves Camera2 ocultas como requisito.
Não escopo MVP: vídeo, 48/108MP, RAW video, LUT social, filtros criativos, SR neural, remoção de objetos, nuvem, retrato sintético, port de GCam, integração de todos os algoritmos das referências.

## Requisitos verificáveis
| ID | Requisito | Aceite inicial proposto |
|---|---|---|
| R01 | Captura confiável | 100/100 disparos de cada rota suportada em bancada; zero crash/ANR, zero perda silenciosa; falha explícita e fallback identificado |
| R02 | Integridade | pixels, stride, CFA, crop, orientação, timestamp e metadados casados; roundtrip DNG validado por leitor independente |
| R03 | Captura responsiva | feedback p95 <=100 ms; preview após disparo p95 <=500 ms quando sessão permitir; medir tempo sensor->save separadamente |
| R04 | Tempo final | alvos iniciais p95 <=2.5 s dia e <=5 s night para 12MP em aparelho alvo; registrar tempo de exposição; recalibrar com M1, não ocultar violações |
| R05 | Memória | 100 capturas e 10 min de preview sem OOM, crescimento retido após estabilização <=10%; orçamento por dispositivo com Java/native/GPU/PSS separados |
| R06 | Fidelidade | zero geração; bordas e movimento preservados; zero ghost grave em 100 cenas desafiadoras avaliadas |
| R07 | Cor | ColorChecker sob luz controlada: alvo mediana DeltaE00 <=3 e p95 <=6, iluminante e espaço definidos; não impor como verdade a cena artística |
| R08 | Ruído/detalhe | em luminância equivalente, melhorar SNR >=2 dB sobre single RAW em regiões estáticas sem perder >10% MTF50; reportar ruído cromático e textura |
| R09 | HDR | teste com chart iluminado: ganho mensurável de latitude útil e menos clipping que single; nenhuma recuperação alegada de áreas saturadas em todos os frames |
| R10 | Fallback | sem RAW, falha GPU, memória/thermal ou permissão: imagem segura, backend declarado; nenhum JPEG recapturado de outro instante fingindo ser mesmo frame |
| R11 | Privacidade | modo avião funcional; nenhum upload, GPS/identificadores opt-in; replay público somente de fixtures licenciadas |
| R12 | Comparação | protocolo preregistrado, >=30 cenas por estrato crítico, repetição >=3, preferência cega com IC 95%, sem regressão severa; ver validação |

Metas quantitativas acima são hipóteses de projeto, a ratificar em M0/M1. Latência depende de luz e sensor. Reportar p50/p95/p99 e falhas, não apenas média. SNR em patch equivalente, MTF e cor junto com aparência; nenhum escore isolado decide.

## Referência competitiva
Congelar como primeiro adversário o iPhone 17 Pro (modelo disponível e especificações oficiais verificadas, não afirmação de que é o mais novo): Photonic Engine, Deep Fusion, Smart HDR, ProRAW e estilos. Se outro modelo estiver fisicamente disponível, documentar mudança antes da coleta. Adversários também: câmera OEM do Poco, Camera2 JPEG, Lens legado, ambos PhotonCamera. Teste entre aparelhos mede sistema completo, não só software; teste no mesmo Poco isola melhor o pipeline. Critério para alegar "melhor": preferência cega estatisticamente sustentada nos estratos definidos, sem regressão relevante de confiabilidade/tempo e com comparação pública reproduzível. Até lá usar "meta", nunca claim comercial.

## Experiência
Captura state machine: initializing, preview, focusing, capture, processing background queue, saved, recoverable failure, permission denied, paused. Feedback háptico com acessibilidade, não bloquear preview para toda renderização quando seguro. Galeria diferencia captura salva/pendente/falha; resultado atômico, sem duplicação. O JPEG OEM pode ser salvo como fallback ou original explicitamente escolhido. Configurações técnicas permanecem em laboratório; o modo Auto apresenta poucas escolhas. Export DNG opcional mantém origem e metadados; JPEG SDR inicialmente.

## Definition of Done
Código, testes, evidência física quando necessária, licenças, perfil e regressão, documentação, métricas não inventadas, revisão, sem segredo/log privado, rollback. Release experimental separado de produção.
