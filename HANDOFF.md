> **Handoff histórico de 03/12/2026.** Não retomar SHA, ambiente ou distribuição antigos. A distribuição atual usa GitHub Releases; consultar AGENTS.md, HEAD, evidências atuais e TODO oficial. Não instalar ou enviar APKs por serviços temporários por causa deste documento.

# Handoff NOUS-Camera | 03/12/2026

Continue a validação do AdaptivePhotoNet no Poco X8 Pro (8 GB). A integração e a compilação estão concluídas. A pergunta em aberto é se a receita melhora selfies em contraluz e outras fotos comuns no aparelho.

## Ponto de partida

Use o workspace atual no Windows, C:\Users\Felipe CPD\AndroidStudioProjects\NOUS-Camera. Repositório privado felipeolimadev/NOUS-Camera, branch main, HEAD 7998aa59121b9d8ed33ab4106514891e95e0991e. Preserve as alterações locais em AGENTS.md e PLAN.md e o arquivo AGENT_PROMPT_ADAPTIVEPHOTONET.md. Leia todos os arquivos de fonte, recursos, testes, configuração e documentação do projeto antes de editar. Comece por AGENTS.md, DESIGN.md, PLAN.md e pelo prompt detalhado existente. Use Context Mode para documentos grandes. Exclua caches, binários e segredos da leitura.

O prompt anterior ainda cita Sendit. A preferência mais recente é enviar cada novo APK diretamente da android-vm a https://bashupload.app e entregar o link. O APK atual já foi entregue. O link anterior era de uso único. Não o abra para testar. Tamanho 107338190 bytes, SHA-256 d0c8823b223a21bbdd02a0092774fd187b1ee6addc7fb929533c7eabc0d37fb0. Há uma cópia app-debug.apk na raiz. Na última consulta ao ADB não havia aparelho. A instalação de versões antigas no Poco e os testes dessas versões não validam este build.

## Primeira execução

1. Consulte adb devices -l usando o SDK em %LOCALAPPDATA%\Android\Sdk\platform-tools. Identifique o Poco (serial anteriormente observado PZLNMRJNQSBER88T). Confira o hash da cópia local e use adb -s SERIAL install -r app-debug.apk para atualizar preservando dados. Se houver conflito de assinatura, registre e pare antes de qualquer desinstalação.
2. Em Ajustes, baixe o peso do Hugging Face pelo app. Confira a licença, revisão e SHA-256 registrados no catálogo. Com o peso instalado, revele uma imagem offline. Rastreie a execução desde o diagnóstico até a decisão final do QualityGate. O download concluído, sozinho, não comprova inferência. Consulte engine/router/AdaptivePhotoNetRunner.kt (ONNX CPU, miniatura 224×224) e AdaptivePhotoRetouchProcessor.kt (receita aplicada à resolução de trabalho). Diferencie receita prevista, operações executadas, intensidade aprovada e possível retorno ao original. Registre falhas e fallback.
3. Use a mesma selfie de contraluz se disponível e autorizada no aparelho. Compare original, pipeline anterior e receita a intensidades iguais. Observe se a luz no rosto melhora sem lavar a barba, mudar a cor da pele ou estourar a parede clara. Repita com interiores, exteriores, pouca luz, diferentes tons de pele e fotos já equilibradas. Registre preferência humana quando houver avaliador, além de latência, memória, falhas e qualidade observada. Fotos e resultados ficam no Poco. Corrija problemas reproduzíveis e repita os casos afetados. Sem aparelho, registre o bloqueio e limite as conclusões à inspeção de código.

## Se houver correção que exija build

Use a android-vm vm-93c53f600404472aafb0f697fa844340, equipe acct-2b0166ad0e134888b342a56a1a7f9024, clone ~/workspaces/NOUS-Camera, JDK 17 e SDK /opt/android-sdk. Sincronize e confira o SHA pretendido. Execute bash ./gradlew --no-daemon assembleDebug na VM. Calcule sha256sum do app/build/outputs/apk/debug/app-debug.apk e envie da própria VM com curl -fsS -T app/build/outputs/apk/debug/app-debug.apk https://bashupload.app/. Entregue o link recebido sem consumir o download. Registre qual versão foi instalada e quais cenários ainda dependem de validação.
