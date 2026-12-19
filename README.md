# Enquadra

Protótipo Android estilo Framed: coach de enquadramento com Gemini.

- Preview Camera2 fit-center com grade dos terços
- Scan: manda o frame pro gemini-2.5-flash e desenha a moldura sugerida com dica
- Filtros ao vivo Original / CINE / DUSK (ColorMatrix)
- Foto em resolução cheia via ImageReader JPEG

Chave da API: cole a sua do Google AI Studio no botão ⚙ do app. Nenhuma chave no código.

Build manual sem Gradle: ./build.sh (JDK17 + SDK34 em ~/workspace/tools/android).

- Rastreamento da moldura: template matching piramidal ZNCC (SceneFrameTracker), moldura acompanha a cena ao mover a câmera
