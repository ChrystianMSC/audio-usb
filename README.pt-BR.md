# Audio USB

[English](README.md) | **Português**

Toca o áudio do PC (Windows) no celular Android pelo cabo USB, com baixa latência.

- **USB, não Wi-Fi.** O áudio passa pelo `adb reverse`, sem depender da sua rede.
- **Duas formas de ouvir.** Use o pequeno app Android ou só o Chrome, sem instalar nada no celular.
- **Toca em segundo plano.** O app continua com a tela apagada e se mistura ao som dos outros apps.
- **Buffer adaptativo.** Fica tão pequeno quanto a conexão permite e corrige a diferença de relógio entre os aparelhos.

## Requisitos

- Windows com [Python](https://www.python.org/downloads/) 3.10 ou mais novo no `PATH`
- Celular Android (Android 10 ou mais novo para o app) e um cabo USB de dados
- [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) (`adb`)

## Preparar (uma vez só)

1. **No celular**, ative as *Opções do desenvolvedor* (Configurações > Sobre o telefone > toque 7x em "Número da versão") e ligue a **Depuração USB**.
2. **No PC**, clone o repositório:

   ```bat
   git clone https://github.com/ChrystianMSC/audio-usb.git
   cd audio-usb
   ```

3. Baixe o Platform-Tools e extraia de modo que exista `audio-usb\platform-tools\adb.exe`. Se o `adb` já está no `PATH`, pule este passo.
4. Opcional: [compile e instale o app Android](#compilar-o-app-android).

## Usar

1. Ligue o celular no USB e aceite o aviso de depuração na primeira vez.
2. Dê dois cliques em `iniciar.bat`. Na primeira vez ele cria o ambiente Python e instala as dependências.
3. No celular, toque em **Tocar** no app Audio USB, que abre sozinho se estiver instalado. Sem o app, abra <http://localhost:8765> no Chrome e toque em **Tocar**.

Para parar, feche a janela do `iniciar.bat`.

### Opções

Passe para o `iniciar.bat` (ele espera o celular conectar primeiro):

| Opção | Descrição |
| --- | --- |
| `--list` | Lista as saídas de áudio que podem ser capturadas e sai |
| `--device "nome"` | Captura a saída cujo nome contém `nome`, em vez da padrão |
| `--lan` | Aceita também conexões do navegador pela rede local |

> [!WARNING]
> Não há autenticação. Com `--lan`, qualquer pessoa na sua rede pode ouvir o áudio do PC. Além disso, o Chrome bloqueia o AudioWorklet em HTTP fora do `localhost`, então a página normalmente não toca pelo Wi-Fi. O USB é o modo recomendado.

## Compilar o app Android

Não precisa de Android Studio nem Gradle. Você precisa de:

- Um JDK (17 ou mais novo), localizado pelo `JAVA_HOME` ou em `%USERPROFILE%\.jdks`
- `build-tools` e `platforms` do Android SDK, dentro de `android-sdk\`. Com as [ferramentas de linha de comando](https://developer.android.com/studio#command-line-tools-only):

  ```bat
  sdkmanager --sdk_root=android-sdk "build-tools;36.0.0" "platforms;android-36"
  ```

Depois compile e instale no celular conectado (`--install` usa `platform-tools\adb.exe`):

```bat
python android\build_apk.py --install
```

O resultado é `AudioUSB.apk`. A primeira compilação cria uma chave local, `android\debug.keystore`. Guarde-a: o Android só aceita atualizações assinadas com a mesma chave. Ela é ignorada pelo Git.

## Mais detalhes

Funcionamento interno, estrutura do projeto, testes e solução de problemas estão no [README em inglês](README.md#how-it-works).

## Licença

[MIT](LICENSE)
