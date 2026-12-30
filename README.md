# Audio Studio — etapa 4

Novo: EQ paramétrico (passa-altas, shelf de graves, 2 bandas paramétricas, shelf de agudos, passa-baixas; 12 dB/oitava nos filtros de passagem) e preset Personalizado salvo.

Etapa 3: fade-in/out (na seleção), ganho e normalização a -1 dBFS (seleção ou tudo, antes do EQ) e histórico.

Etapa 4: exportação MP3 (192 kbps, LAME via com.github.axet:lame:1.0.9, LGPL 3.0) e FLAC (codificador do Android).

## Compilar no Windows
1. Instale o Android Studio (inclui JDK e SDK). No SDK Manager, instale o Android SDK 35.
2. Extraia o zip, abra a pasta AudioStudio (File > Open) e aguarde o Gradle Sync (precisa de internet na 1ª vez).
3. Menu Build > Build App Bundle(s) / APK(s) > Build APK(s).
4. APK: app\build\outputs\apk\debug\app-debug.apk

Terminal (com Gradle 8.9 instalado): `gradle wrapper`, depois `.\gradlew.bat assembleDebug`.

## Instalar no celular (Android 8+)
Ative Opções do desenvolvedor > Depuração USB e clique em Run; ou copie o APK e permita a instalação.

## Estado
NÃO compilado nem testado. Implementado: importação (mono/estéreo), reprodução, forma de onda, zoom, seleção,
cortes, marcadores, desfazer/refazer, EQ de 31 bandas em tempo real, presets, exportação WAV (inclui cortes e EQ).

Pendente:
- Nenhuma etapa; falta validar em aparelho.

Limitações: o projeto não é salvo se o app for fechado; o zoom máximo é 256 amostras por pixel;
reforços fortes no EQ podem saturar (clipping).

## Testes no aparelho
Importe MP3/WAV/M4A; confira se o cursor acompanha o som; exclua um trecho, desfaça e refaça;
mova as bandas durante a reprodução; exporte para Downloads e ouça em outro player; teste um arquivo longo.
