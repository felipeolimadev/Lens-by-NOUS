# Changelog

Registro contínuo de alterações. Entradas novas devem indicar a branch exata e possuir ID único.

<!-- NOUS-CHANGELOG-ENTRIES -->
- [hybrid-changelog-v1] [main] **Melhorias:** O histórico de mudanças combina notas registradas pelos agentes e commits não documentados, organizado por categoria na release e no Updates.
- [manual-consumer-sync-v1] [main] **Melhorias:** A publicação do Design System não dispara mais builds nem atualiza automaticamente a dependência; compilações automáticas ficam restritas a alterações relevantes do aplicativo.

- [lens-main-ds-policy-001] [main] **Melhorias:** Atualiza as instruções do consumidor para usar a main oficial do NOUS Design System e versões Maven imutáveis, preservando pins legados até migração deliberada e bloqueando builds cruzados automáticos.

- [nous-coordination-v1] [main] **Infraestrutura:** Adota coordenação obrigatória por Issues privadas do Hub e Project #1; nenhuma alteração funcional ou de distribuição.

- [lens-governance-20261216] [main] **Melhorias:** Centraliza tarefas, identifica planejamento antigo e atualiza regras de CI e distribuição, preservando pipeline fotográfico e dependências.

- [lens-immutable-pipeline-20261216] [main] **Melhorias:** Adota workflow de infraestrutura fixado por SHA com verificação de pin imutável e sem escrita de dependências pela CI. Mantém o pin atual e os gates de distribuição.

- [coordination-v2-20261216] [main] **Melhorias:** Adota leases temporárias e checkpoints não bloqueantes do NOUS v2, sem alterar aplicativo ou pin.
