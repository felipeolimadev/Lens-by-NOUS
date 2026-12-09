# Sessão de testes fotográficos (P0–P2)

Em Calibração e Hardware > Sessão de testes fotográficos > Abrir sessão de testes.
Instale o AdaptivePhotoNet nos ajustes antes de começar, se disponível. Capture as nove
situações propostas usando o visor real do Lens; não use a galeria. Cada captura recebe
um identificador de tentativa e passa pela mesma Sala de Revelação do modo Auto.

A foto JPEG original é escrita diretamente em armazenamento privado persistente. Quando
o CameraX confirma a gravação, um marcador atômico registra a captura. O processamento
gera JPEG final a 100% da saída escolhida pelo QualityGate, log e metadados por cenário.
O marcador de conclusão é gravado por último. Volte à sessão para ver o resultado,
retomar uma revelação interrompida ou refazer uma amostra. Uma amostra concluída anterior
é preservada até que a substituta tenha todos os artefatos. Não é necessário salvar
na galeria nem exportar pacotes individuais. O dial da Sala de Revelação não altera
o resultado padronizado já registrado para o teste.

Os cenários são luz do dia, retrato em contraluz, noite subexposta, noite com luzes fortes,
luz artificial, objeto em movimento, orientação retrato, orientação paisagem e câmera frontal.
A classificação do cenário é escolhida pelo usuário; a análise real, a câmera selecionada,
a orientação alvo, o EXIF e o resultado de processamento ficam separados no relatório.

Ao terminar os nove cenários, a sessão executa automaticamente o diagnóstico completo do
hardware e das inferências sintéticas. O JSON persistente pode ser refeito manualmente;
refazer uma foto invalida o diagnóstico anterior após concluir a nova amostra.
Selecione Salvar pacote ZIP e escolha o destino pelo seletor de documentos do Android.

Estrutura:
- manifest.json
- device-diagnostics.json
- scenarios/<id>/original.jpg
- scenarios/<id>/processed.jpg
- scenarios/<id>/processing-log.txt
- scenarios/<id>/capture.json

O original conserva seus bytes e EXIF, podendo conter metadados pessoais. O resultado
é JPEG com pixels normalizados, sem copiar EXIF do original. O JSON por amostra contém
metadados técnicos de captura, câmera, ISO/exposição, orientação, RAW quando disponível,
processamento, QualityGate e execução das operações. Não exportamos buffers RAW inteiros,
identificadores únicos, nem enviamos dados automaticamente. A exportação requer consentimento.
Se o processo for encerrado após a confirmação da captura e antes da revelação terminar,
retome usando a foto original persistida; RAW volátil não sobrevive ao encerramento.
Uma captura interrompida antes da confirmação pode precisar ser refeita.

Limpar sessão remove apenas arquivos privados da sessão, com confirmação; não altera galeria,
modelos ou preferências. Fechar o app ou atualizar o APK normalmente mantém os dados;
desinstalar ou limpar dados do app remove a sessão.

Validação: teste instrumental adicionado para reabertura de captura pendente e bloqueio
do ZIP incompleto. Build completo e testes reais no Poco ainda necessários. Use android-vm
e instalação de atualização sem limpar dados. Para validar, capture uma amostra, feche e
reabra, confira o resultado e retome uma revelação pendente; complete os cenários, confira
o relatório e a integridade do ZIP e confirme que refazer mantém a anterior até conclusão.
