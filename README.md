<p align="center">
  <img src="art/zipt.png" width="128" alt="Ícone do Zipt">
</p>

<h1 align="center">Zipt</h1>

<p align="center">
  Compactador e descompactador de arquivos bonito, rápido e de código aberto para <b>Windows</b> e <b>Android</b>.<br>
  Feito 100% em Kotlin com Compose.
</p>

<p align="center">
  <a href="https://github.com/Ald3b4r4n/Zipt/releases/latest"><b>⬇ Baixar a última versão</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/inicio-desktop-escuro.png" width="640" alt="Zipt no Windows">
  <img src="docs/screenshots/inicio-celular-escuro.png" width="200" alt="Zipt no celular">
</p>

## Formatos

| Formato | Abrir e extrair | Criar |
|---|:---:|:---:|
| `.zip` (inclusive com senha ZipCrypto/AES) | ✅ | ✅ (senha AES-256 opcional) |
| `.7z` (inclusive com senha) | ✅ | ✅ (LZMA2) |
| `.rar` (RAR4 e RAR5, com senha e em volumes `.partN.rar`) | ✅ | ✅ ¹ (sem compressão, senha AES-256 opcional) |
| `.tar` | ✅ | ✅ |
| `.tar.gz` / `.tgz` | ✅ | ✅ |
| `.gz` (um arquivo) | ✅ | ✅ |
| `.cab` (sem compressão, MSZIP e LZX) | ✅ | ✅ (MSZIP) |
| `.tar.bz2`, `.tar.xz`, `.bz2`, `.xz` | ✅ | ✅ |
| `.tar.zst`, `.zst` (Zstandard) | ✅ | ✅ |
| `.tar.lz4`, `.lz4`, `.tar.lzma`, `.lzma`, `.tar.lz`, `.lz` (lzip), `.tar.Z`, `.Z` | ✅ | — |
| `.lzh` / `.lha` (lh0, lh4 a lh7) | ✅ | — |
| `.iso` (ISO 9660, Joliet, Rock Ridge e UDF até 2.01) | ✅ | — |
| `.cpio`, `.deb` / `.ar` | ✅ | — |
| Variantes de ZIP, RAR e 7Z: `.zipx` ², `.jar`, `.apk`, `.cbz`, `.cbr`, `.cb7`… | ✅ | — |

¹ O contêiner RAR 5.0 é documentado pela RARLAB, mas o algoritmo de compressão é proprietário e não pode ser recriado. O `.rar` do Zipt segue essa especificação (conferido com o 7-Zip) e agrupa os arquivos sem reduzir o tamanho; para diminuir, use 7Z, ZIP ou TAR.ZST. Com senha, os nomes dos arquivos também ficam ocultos.

² Exceto itens comprimidos com LZMA ou PPMd dentro do ZIP.

O formato é detectado pelo conteúdo, não só pela extensão.

## Recursos

- **Navegue dentro do arquivo** antes de extrair: pastas, busca, seleção de itens e detalhes (tamanho original, compactado, taxa).
- **Extraia tudo ou só o que marcar**, para uma subpasta com o nome do arquivo ou para onde escolher; **teste a integridade** sem extrair.
- **Compacte arquivos e pastas** escolhendo formato, nível de compressão (Nenhuma, Rápido, Normal, Máximo) e senha (ZIP e RAR).
- Progresso com velocidade e tempo restante, **cancelamento** a qualquer momento (sem deixar arquivo pela metade) e histórico das últimas atividades.
- **Seguro**: bloqueia caminhos maliciosos (*zip slip*), confere CRC/checksums e nunca sobrescreve arquivos existentes.
- **Interface responsiva**: barra inferior no celular, trilho lateral em telas médias e painel de detalhes em telas largas. Tema escuro, claro ou do sistema.
- **Atualização automática** pelo GitHub Releases: avisa quando há versão nova, baixa, confere o SHA-256 (e, no Android, pacote e assinatura) e abre o instalador.
- Tela **Sobre** com o desenvolvedor e os links do projeto.
- **Windows**:
  - **menu do Windows 11** (sem "Mostrar mais opções"): "Extrair com Zipt" nos compactados (extrair aqui, extrair para "pasta\\", extrair para…, abrir, testar) e "Compactar com Zipt" nos demais itens (direto em ZIP/7Z ou com opções). Ative em Ajustes > Integração com o Windows; na primeira vez o Windows pede administrador para confiar no certificado do Zipt;
  - submenu "Zipt" no menu clássico e "Enviar para > Zipt (compactar)", ativados na primeira execução;
  - aparece em "Abrir com" e em Aplicativos padrão para todos os formatos suportados (botão "Tornar padrão"); extensões que nenhum programa abre já ficam vinculadas ao Zipt;
  - instalador, arrastar e soltar e instância única.
- **Android**: abre arquivos vindos de outros apps, recebe "Compartilhar com Zipt" para compactar, tarefas longas seguem em segundo plano com progresso na notificação.

<p align="center">
  <img src="docs/screenshots/arquivo-desktop-escuro.png" width="560" alt="Conteúdo de um arquivo">
  <img src="docs/screenshots/arquivo-celular-claro.png" width="170" alt="Arquivo no celular, tema claro">
</p>
<p align="center">
  <img src="docs/screenshots/compactar-desktop-claro.png" width="560" alt="Compactar">
  <img src="docs/screenshots/sobre-celular-escuro.png" width="170" alt="Sobre">
</p>

## Downloads

Cada [release](https://github.com/Ald3b4r4n/Zipt/releases) traz:

| Arquivo | Plataforma |
|---|---|
| `Zipt-x.y.z-android.apk` | Android 8.0+ |
| `Zipt-x.y.z-windows-setup.exe` | Instalador para Windows 10/11 (64 bits) |
| `Zipt-x.y.z-windows.msi` | Pacote MSI para Windows |
| `Zipt-x.y.z-windows-portable.zip` | Versão portátil (sem instalação) |
| `SHA256SUMS.txt` | Somas de verificação (usadas também pelo atualizador) |

Os pacotes do Windows já incluem o Java; não é preciso instalar nada além do Zipt.

## Estrutura

```
core/      Formatos, leitura/gravação, CAB, LZH, ISO/UDF e gravação de RAR próprios, segurança de caminhos — Kotlin/JVM
ui/        Interface Compose compartilhada pelo desktop e pelo Android
desktop/   App Windows (Compose Multiplatform)
android/   App Android (Jetpack Compose, serviço em primeiro plano)
art/       Ícone e o script que gera todas as variações
scripts/   Build, limpeza e publicação
```

Bibliotecas: [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/) e [XZ for Java](https://tukaani.org/xz/java.html) (7z, tar, gz, bz2, xz), [junrar](https://github.com/junrar/junrar) (leitura de RAR), [zip4j](https://github.com/srikanth-lingala/zip4j) (ZIP com senha) e [zstd-jni](https://github.com/luben/zstd-jni) (Zstandard). CAB, LZH, imagens de disco e a gravação de RAR (pela [especificação pública](https://www.rarlab.com/technote.htm)) são implementações próprias.

## Compilar

Requisitos: JDK 17+ e Android SDK (variável `ANDROID_HOME` ou `local.properties` com `sdk.dir`).
Não é preciso Android Studio nem emulador: tudo é feito pelo Gradle.

```powershell
# Testes + todas as plataformas; deixa só os pacotes em dist\ e apaga os resíduos de build
.\scripts\build.ps1

# Partes isoladas
.\gradlew.bat :core:test
.\gradlew.bat :android:assembleRelease
.\gradlew.bat :desktop:run
.\gradlew.bat :desktop:packageExe
```

Os pacotes do Windows embutem a extensão do menu do Windows 11 (`winshell/`): uma DLL C++ compilada com [llvm-mingw](https://github.com/mstorsjo/llvm-mingw) e um pacote MSIX esparso assinado (Windows SDK). O `build.ps1` chama `scripts/build-winshell.ps1`, que procura o llvm-mingw em `D:\Tools` ou na variável `ZIPT_LLVM_MINGW`.

O APK de release é assinado com a chave indicada em `keystore.properties` (fora do Git):

```properties
storeFile=keystore/zipt-release.jks
storePassword=...
keyAlias=zipt
keyPassword=...
# certificado do pacote do menu do Windows 11
shellPfx=keystore/zipt-shell.pfx
shellPfxPassword=...
```

Para publicar uma nova versão: ajuste `zipt.version` em `gradle.properties`, rode `.\scripts\build.ps1` e depois `.\scripts\release.ps1`.

## Licença

[MIT](LICENSE). As bibliotecas usadas são distribuídas sob suas próprias licenças (Apache 2.0 / BSD / domínio público / Unrar).
