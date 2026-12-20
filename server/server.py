"""
Audio USB - transmite o audio do PC (Windows) para o celular Android via cabo USB.

Como funciona:
  1. Captura o que esta tocando na saida de audio padrao (WASAPI loopback).
  2. Serve uma pagina web + WebSocket em 127.0.0.1:PORTA.
  3. `adb reverse` faz o "localhost:PORTA" do celular apontar para o PC pelo cabo USB.
  4. No celular, abra http://localhost:PORTA no Chrome e toque em "Tocar".
"""

import argparse
import asyncio
import json
import socket
import struct
import subprocess
import sys
from pathlib import Path

import pyaudiowpatch as pyaudio
from aiohttp import web, WSMsgType

WEB_DIR = Path(__file__).resolve().parent / "web"
ADB = Path(__file__).resolve().parent.parent / "platform-tools" / "adb.exe"


def find_loopback(p: pyaudio.PyAudio, name_hint: str | None):
    """Retorna o dispositivo loopback da saida padrao (ou o que contem name_hint)."""
    loopbacks = list(p.get_loopback_device_info_generator())
    if not loopbacks:
        sys.exit("Nenhum dispositivo de loopback WASAPI encontrado.")

    if name_hint:
        for lb in loopbacks:
            if name_hint.lower() in lb["name"].lower():
                return lb
        sys.exit(f"Nenhum dispositivo contendo '{name_hint}'. Use --list para ver as opcoes.")

    wasapi = p.get_host_api_info_by_type(pyaudio.paWASAPI)
    speaker = p.get_device_info_by_index(wasapi["defaultOutputDevice"])
    for lb in loopbacks:
        if speaker["name"] in lb["name"]:
            return lb
    return loopbacks[0]


def find_output_for(p: pyaudio.PyAudio, loopback: dict):
    """Acha o dispositivo de saida real (WASAPI) correspondente ao loopback."""
    wasapi = p.get_host_api_info_by_type(pyaudio.paWASAPI)
    for i in range(wasapi["deviceCount"]):
        d = p.get_device_info_by_host_api_device_index(wasapi["index"], i)
        if d["maxOutputChannels"] > 0 and not d.get("isLoopbackDevice") and d["name"] in loopback["name"]:
            return d
    return None


class Broadcaster:
    def __init__(self):
        self.clients: dict[web.WebSocketResponse, asyncio.Transport] = {}
        self.app_clients: set[asyncio.StreamWriter] = set()   # app Android (TCP puro)
        self.loop: asyncio.AbstractEventLoop | None = None

    def push(self, data: bytes):
        """Chamado pela thread de audio."""
        if (self.clients or self.app_clients) and self.loop:
            self.loop.call_soon_threadsafe(self._send_all, data)

    def _send_all(self, data: bytes):
        for w in list(self.app_clients):
            if not w.is_closing() and w.transport.get_write_buffer_size() < 32 * 1024:
                w.write(data)
        for ws, transport in list(self.clients.items()):
            if ws.closed:
                self.clients.pop(ws, None)
                continue
            # Se o cliente esta atrasado (buffer de envio cheio), descarta o pacote
            # em vez de acumular latencia.
            if transport and transport.get_write_buffer_size() > 256 * 1024:
                continue
            asyncio.ensure_future(ws.send_bytes(data))


def main():
    sys.stdout.reconfigure(line_buffering=True)
    ap = argparse.ArgumentParser(description="Transmite o audio do PC para o celular via USB")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--device", help="parte do nome do dispositivo de saida a capturar")
    ap.add_argument("--list", action="store_true", help="lista os dispositivos de loopback e sai")
    ap.add_argument("--lan", action="store_true",
                    help="aceita conexoes da rede local tambem (Wi-Fi), alem do USB")
    args = ap.parse_args()

    p = pyaudio.PyAudio()

    if args.list:
        for lb in p.get_loopback_device_info_generator():
            print(f"- {lb['name']}  ({int(lb['defaultSampleRate'])} Hz, {lb['maxInputChannels']} canais)")
        return

    dev = find_loopback(p, args.device)
    rate = int(dev["defaultSampleRate"])
    channels = dev["maxInputChannels"]
    frames_per_chunk = rate // 100  # 10 ms por pacote

    bc = Broadcaster()

    def callback(in_data, frame_count, time_info, status):
        bc.push(in_data)
        return (None, pyaudio.paContinue)

    stream = p.open(
        format=pyaudio.paInt16,
        channels=channels,
        rate=rate,
        input=True,
        input_device_index=dev["index"],
        frames_per_buffer=frames_per_chunk,
        stream_callback=callback,
    )

    # O loopback do Windows para de entregar audio quando nada esta tocando, o que
    # faz o celular esvaziar o buffer (falhas) a cada pausa. Tocar silencio na mesma
    # saida mantem o fluxo continuo e com o relogio da placa de som.
    silence_stream = None
    out_dev = find_output_for(p, dev)
    if out_dev:
        out_ch = out_dev["maxOutputChannels"]
        out_rate = int(out_dev["defaultSampleRate"])

        def silence_cb(in_data, frame_count, time_info, status):
            return (bytes(frame_count * out_ch * 2), pyaudio.paContinue)

        try:
            silence_stream = p.open(format=pyaudio.paInt16, channels=out_ch, rate=out_rate,
                                    output=True, output_device_index=out_dev["index"],
                                    frames_per_buffer=out_rate // 100, stream_callback=silence_cb)
        except Exception as e:
            print(f"[aviso] Nao consegui manter o fluxo continuo ({e}). Pausas podem gerar falhas.")

    async def ws_handler(request):
        ws = web.WebSocketResponse(max_msg_size=0)
        await ws.prepare(request)
        await ws.send_str(json.dumps({"rate": rate, "channels": channels, "device": dev["name"]}))
        sock = request.transport.get_extra_info("socket")
        if sock is not None:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        bc.clients[ws] = request.transport
        print(f"[+] Cliente conectado ({request.remote}). Total: {len(bc.clients)}")
        try:
            async for msg in ws:
                if msg.type == WSMsgType.ERROR:
                    break
        finally:
            bc.clients.pop(ws, None)
            print(f"[-] Cliente desconectado. Total: {len(bc.clients)}")
        return ws

    async def app_handler(reader, writer):
        """App Android: cabecalho de 12 bytes (AUSB, taxa, canais) e depois PCM puro."""
        writer.get_extra_info("socket").setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        writer.write(b"AUSB" + struct.pack("<ii", rate, channels))
        bc.app_clients.add(writer)
        print("[+] App Android conectado.")
        try:
            while await reader.read(1024):
                pass
        except OSError:
            pass
        finally:
            bc.app_clients.discard(writer)
            writer.close()
            print("[-] App Android desconectado.")

    async def keep_usb_link():
        """Refaz o adb reverse, para voltar sozinho se o cabo for desconectado."""
        adb = str(ADB) if ADB.exists() else "adb"
        while True:
            if not bc.app_clients:
                for port in (args.port, args.port + 1):
                    try:
                        await asyncio.to_thread(
                            subprocess.run, [adb, "reverse", f"tcp:{port}", f"tcp:{port}"],
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=10,
                            creationflags=subprocess.CREATE_NO_WINDOW)
                    except (OSError, subprocess.TimeoutExpired):
                        pass
            await asyncio.sleep(3)

    async def index(request):
        return web.FileResponse(WEB_DIR / "index.html")

    async def on_startup(app):
        bc.loop = asyncio.get_running_loop()
        default_handler = bc.loop.get_exception_handler()

        def quiet(loop, ctx):
            # Desconexoes abruptas do celular geram ConnectionResetError no Windows: ignora.
            if isinstance(ctx.get("exception"), ConnectionResetError):
                return
            if default_handler:
                default_handler(loop, ctx)
            else:
                loop.default_exception_handler(ctx)

        bc.loop.set_exception_handler(quiet)
        app["tcp"] = await asyncio.start_server(app_handler, "127.0.0.1", args.port + 1)
        app["usb"] = asyncio.create_task(keep_usb_link())
        if silence_stream:
            silence_stream.start_stream()
        stream.start_stream()

    async def on_cleanup(app):
        app["usb"].cancel()
        app["tcp"].close()
        for w in list(bc.app_clients):
            w.close()
        stream.stop_stream()
        stream.close()
        if silence_stream:
            silence_stream.stop_stream()
            silence_stream.close()
        p.terminate()

    app = web.Application()
    app.router.add_get("/", index)
    app.router.add_get("/ws", ws_handler)
    app.router.add_static("/", WEB_DIR)
    app.on_startup.append(on_startup)
    app.on_cleanup.append(on_cleanup)

    host = "0.0.0.0" if args.lan else "127.0.0.1"
    print(f"Capturando: {dev['name']} ({rate} Hz, {channels} canais)")
    print("No celular, abra o app Audio USB e toque em Tocar.")
    print(f"(Ou, sem o app, no Chrome: http://localhost:{args.port})")
    print("Ctrl+C para sair.\n")
    web.run_app(app, host=host, port=args.port, print=None)


if __name__ == "__main__":
    main()
