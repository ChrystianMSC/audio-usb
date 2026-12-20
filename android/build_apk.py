"""Compila o app Android e instala no celular, sem Android Studio nem Gradle.

Precisa de um JDK e, em android-sdk/, de build-tools e platforms.
Uso: python android/build_apk.py [--install]
"""
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP, OUT, SDK = ROOT / "android", ROOT / "android" / "build", ROOT / "android-sdk"


def newest(folder: Path) -> Path:
    items = sorted(folder.glob("*")) if folder.exists() else []
    if not items:
        sys.exit(f"Nao encontrado: {folder}")
    return items[-1]


def run(*cmd):
    subprocess.run([str(c) for c in cmd], check=True)


jdk = Path(os.environ.get("JAVA_HOME") or newest(Path.home() / ".jdks"))
java, javac, keytool = (jdk / "bin" / f"{n}.exe" for n in ("java", "javac", "keytool"))
tools = newest(SDK / "build-tools")
platform = newest(SDK / "platforms") / "android.jar"

shutil.rmtree(OUT, ignore_errors=True)
(OUT / "classes").mkdir(parents=True)

run(tools / "aapt2.exe", "compile", "--dir", APP / "res", "-o", OUT / "res.zip")
run(tools / "aapt2.exe", "link", "-I", platform, "--manifest", APP / "AndroidManifest.xml",
    "--java", OUT / "gen", "-o", OUT / "base.apk", OUT / "res.zip")
sources = [*(APP / "src").rglob("*.java"), *(OUT / "gen").rglob("*.java")]
run(javac, "-encoding", "UTF-8", "--release", "17", "-cp", platform, "-d", OUT / "classes", *sources)
run(java, "-cp", tools / "lib" / "d8.jar", "com.android.tools.r8.D8", "--release", "--min-api", "29",
    "--lib", platform, "--output", OUT, *(OUT / "classes").rglob("*.class"))
with zipfile.ZipFile(OUT / "base.apk", "a", zipfile.ZIP_DEFLATED) as z:
    z.write(OUT / "classes.dex", "classes.dex")
run(tools / "zipalign.exe", "-f", "4", OUT / "base.apk", OUT / "aligned.apk")

# Chave local de teste; guarde-a, pois atualizar o app exige a mesma assinatura.
key = APP / "debug.keystore"
if not key.exists():
    run(keytool, "-genkeypair", "-keystore", key, "-storepass", "android", "-keypass", "android",
        "-alias", "debug", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
        "-dname", "CN=Audio USB")
apk = ROOT / "AudioUSB.apk"
run(java, "-jar", tools / "lib" / "apksigner.jar", "sign", "--ks", key, "--ks-pass", "pass:android",
    "--out", apk, OUT / "aligned.apk")
print(f"APK: {apk}")

if "--install" in sys.argv:
    run(ROOT / "platform-tools" / "adb.exe", "install", "-r", apk)
