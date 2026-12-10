# Lens Next: programa de engenharia RAW-first

Estado: planejamento, 10/12/2026. Nenhum componente de produção migrado nesta fase.
Branch: lens-next/raw-first. Base congelada: f98fffd7e1bf0fb7cd730d588483fbf09dbf6c7b.
A main é a referência legada e deve continuar intacta. Este branch contém o legado para comparação, não como arquitetura obrigatória. O código novo será desenvolvido isoladamente, sem copiar o motor inteiro de terceiros.

## Documentos normativos
1. [Product requirements](01-product-requirements.md): escopo, UX, métricas e definição de vitória.
2. [Research and upstream audit](02-research.md): evidências e decisão build vs reuse.
3. [System architecture](03-architecture.md): limites, interfaces, dados, segurança.
4. [Capture and sensor](04-capture.md): sessão, RAW, exposição, ZSL e movimento.
5. [Imaging and GPU](05-imaging.md): fusão, ISP, calibração, saída.
6. [Validation and release](06-validation.md): datasets, testes, métricas, avaliação cega, CI.
7. [Licenses and risk](07-licenses-risks.md): gates e riscos de terceiros.
8. [Roadmap](08-roadmap.md): marcos, dependências, critérios.
9. [Execution backlog](TODO.md): tarefas identificáveis e aceites.
10. [Decision records](09-decisions.md): decisões provisórias e condições de reversão.
11. [NOUS Design System](10-design-system.md): contrato obrigatório de consumo e contribuição upstream.

## Regra de execução
A cada mudança: issue/task ID, evidência inicial, hipótese, implementação mínima, teste determinístico, comparação A/B, perfil real quando aplicável, decisão e rollback. Nenhum agente deve declarar suporte físico sem prova no dispositivo. Qualidade e estabilidade antes de quantidade de features. Não alterar main, publicar APK estável, usar segredos de terceiros nem distribuir pesos sem aprovação.

## Primeira entrega
M0: congelar baseline e criar um laboratório novo capaz de descobrir e capturar JPEG e RAW simultâneos ou sequenciais dentro da mesma sessão quando suportado. A prova real no Poco é gate de entrada para fusão; não portar IA, dezenas de filtros ou UI de terceiros. M1 começa apenas após uma captura RAW válida reproduzível. Todas as metas são propostas de engenharia, não resultados medidos.
