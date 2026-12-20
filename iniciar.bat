@echo off
setlocal
cd /d "%~dp0"
set PORT=8765

rem --- Localiza o adb (pasta local platform-tools ou no PATH) ---
set "ADB=%~dp0platform-tools\adb.exe"
if not exist "%ADB%" (
  where adb >nul 2>nul && (set "ADB=adb") || (
    echo [!] adb nao encontrado.
    echo     Baixe o "SDK Platform-Tools" para Windows no site oficial do Android:
    echo     https://developer.android.com/tools/releases/platform-tools
    echo     e extraia a pasta "platform-tools" dentro de: %~dp0
    pause
    exit /b 1
  )
)

rem --- Ambiente Python ---
if not exist ".venv\Scripts\python.exe" (
  echo Criando ambiente Python...
  python -m venv .venv || (echo [!] Python nao encontrado. & pause & exit /b 1)
  ".venv\Scripts\python.exe" -m pip install -q -r requirements.txt
)

rem --- Liga o celular ao PC pelo USB ---
echo Aguardando o celular (USB com "Depuracao USB" ativada)...
"%ADB%" wait-for-device
"%ADB%" reverse tcp:%PORT% tcp:%PORT% || (echo [!] Falha no adb reverse. & pause & exit /b 1)
echo Celular conectado.

rem --- Abre o app no celular ---
"%ADB%" shell am start -n com.audiousb/.MainActivity >nul 2>nul

".venv\Scripts\python.exe" server\server.py --port %PORT% %*
pause
