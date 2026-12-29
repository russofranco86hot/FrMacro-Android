#!/usr/bin/env python3
"""Prueba FrMacro de extremo a extremo en un emulador ya arrancado (720x1280, 320 ppp).

Cada macro de prueba se lanza sola cuando la app de demostración muestra su cabecera "CAB <nombre>".
Uso: probar.py CARPETA_DE_RESULTADOS [PRUEBA...]
En un emulador sin aceleración, alarga las esperas con la variable LENTO (por ejemplo LENTO=4).
"""
import base64
import http.server
import json
import os
import pathlib
import re
import struct
import subprocess
import sys
import threading
import time
import zlib

PACKAGE = "com.russofranco.frmacro"
SERVICE = f"{PACKAGE}/{PACKAGE}.service.FrService"
ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = pathlib.Path(sys.argv[1])
SLOW = float(os.environ.get("LENTO", "1"))
failures = []


def adb(*args, binary=False, timeout=120, stdin=subprocess.DEVNULL):
    result = subprocess.run(["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout * SLOW, stdin=stdin)
    return result.stdout if binary else result.stdout.decode(errors="replace")


def shell(command, **kw):
    return adb("shell", command, **kw)


def log():
    return adb("logcat", "-d", "-s", "FrMacro", "-v", "raw")


def shot(name):
    (OUT / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=subprocess.PIPE, timeout=60 * SLOW).stdout)


def expect(name, pattern, seconds, since=None):
    """since: nombre de la macro; sólo cuenta lo anotado desde que empezó."""
    end = time.time() + seconds * SLOW
    while time.time() < end:
        text = log()
        if since:
            text = text.rpartition(f"▶ {since}\n")[2] if f"▶ {since}\n" in text else ""
        if re.search(pattern, text):
            print(f"BIEN  {name}", flush=True)
            return True
        time.sleep(1)
    failures.append(name)
    shot(f"fallo-{name}")
    print(f"MAL   {name}: no apareció /{pattern}/\n      " + "\n      ".join(log().splitlines()[-15:]), flush=True)
    return False


def page(tag, mode, *extra):
    adb("logcat", "-c")
    shell(f"am start -n demo.page/demo.PageActivity --es mode {mode} --es tag {tag} {' '.join(extra)}")


def icon():
    """PNG igual que el icono de la app de demostración."""
    rows = b"".join(b"\0" + b"".join(bytes(((x // 12 * 53 + y // 12 * 29) % 256, (x // 12 * 91 + y // 12 * 17) % 256, (x // 12) * (y // 12) * 37 % 256))
                                     for x in range(96)) for y in range(96))
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 96, 96, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")
    return base64.b64encode(png).decode()


def step(kind, **params):
    return {"type": kind, "params": params}


def macro(name, *actions, triggers=None, constraints=()):
    return {"id": name, "name": name, "enabled": True, "actions": list(actions), "constraints": list(constraints),
            "triggers": triggers or [step("t_text", text=f"CAB {name}", app="demo.page")]}


MACROS = [
    macro("Larga", step("longshot", target="window"), step("log", text="hecho")),
    macro("Bajar", step("autoscroll", method="down", pdf=True), step("log", text="capturas={capturas}")),
    macro("Lista", step("autoscroll", method="node"), step("log", text="capturas={capturas}")),
    macro("Paginas", step("autoscroll", method="right"), step("log", text="capturas={capturas}")),
    macro("Region", step("autoscroll", method="right", target="region", rect="0,300,720,600"), step("log", text="capturas={capturas}")),
    macro("Quieta", step("autoscroll", method="right"), step("log", text="capturas={capturas}")),
    macro("Copiar", step("copy_scroll", to="var", var="todo"), step("write", file="todo.txt", text="{todo}", append=False), step("log", text="copiado")),
    macro("Clics", step("repeat", times=5), step("tap_text", text="Sumar"), step("endrepeat"),
          step("wait_for", cond=step("c_text", text="clics 5"), timeout=8000), step("log", text="cumplido={cumplido}")),
    macro("Imagen", {**step("log", text="NO DEBE SALIR"), "off": True}, step("tap_image", image=icon(), timeout=15000),
          step("wait_for", cond=step("c_text", text="icono tocado"), timeout=8000), step("log", text="icono={cumplido} en {imagen}")),
    macro("Acceso", step("log", text="acceso directo"), triggers=[step("t_interval", minutes=9999)]),
    macro("Escribir", step("tap", at="300,520"), step("wait", ms=1500), step("input", text="hola {macro}"),
          step("wait_for", cond=step("c_text", text="hola Escribir"), timeout=8000), step("log", text="escrito={cumplido}")),
    macro("Ocr", step("read_region", rect="0,40,720,500", var="leido"), step("log", text="ocr={leido}")),
    macro("Color", step("if", cond=step("c_pixel", at="700,100", color="#FFFF00", tolerance=30)), step("log", text="amarillo"), step("endif")),
    macro("Varios", step("vibrate"), step("notify", text="aviso"), step("volume", level="40"), step("clip", text="hola"), step("toast", text="hola"),
          step("set", var="z", mode="calc", value="2 * (3 + 4)"), step("extract", text="abc 123", regex="(\\d+)", var="n"),
          step("http", url=f"http://10.0.2.2:{os.environ.get('PUERTO', '8765')}/", path="d[1].n", var="r"), step("log", text="varios {z} {n} {r} {http_estado}"), step("key", key="home"),
          step("wait", ms=3000), step("open_app", app="demo.page"), step("wait_for", cond=step("c_app", app="demo.page"), timeout=15000),
          step("log", text="reabierta={cumplido}")),
    macro("Cerrar", step("log", text="demo cerrada"), triggers=[step("t_app", app="demo.page", event="close")]),
    macro("Condicion", step("log", text="NO DEBE SALIR"), triggers=[step("t_app", app="demo.page")],
          constraints=[step("c_compare", left="{bateria}", op="lt", right="0")]),
    macro("Volumen", step("log", text="doble volumen"), triggers=[step("t_volume", key="down", press="double")]),
    macro("Bateria", step("log", text="bateria baja"), triggers=[step("t_battery", event="below", level=30)]),
    macro("Aviso", step("log", text="aviso {notif_titulo}|{notif_texto}"), triggers=[step("t_notification", contains="oferta")]),
]


class Server(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"d":[{"n":"a"},{"n":"b7"}]}')

    def log_message(self, *args):
        pass


def install():
    adb("root")
    time.sleep(3)
    adb("wait-for-device")
    shell("settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; svc power stayon true; input keyevent 82; "
          "settings put secure enabled_accessibility_services none")
    for apk in ("demo/build/outputs/apk/debug/demo-debug.apk", "app/build/outputs/apk/debug/app-debug.apk"):
        result = adb("install", "-r", "-g", str(ROOT / apk), timeout=300)
        assert "Success" in result, result
    (OUT / "macros.json").write_text(json.dumps(MACROS))
    adb("push", str(OUT / "macros.json"), "/data/local/tmp/m.json")
    shell(f"am force-stop {PACKAGE}; run-as {PACKAGE} mkdir -p files; cat /data/local/tmp/m.json | run-as {PACKAGE} sh -c 'cat > files/macros.json'")
    time.sleep(2)
    shell(f"settings put secure enabled_accessibility_services {SERVICE}; settings put secure accessibility_enabled 1")
    shell(f"cmd notification allow_listener {PACKAGE}/{PACKAGE}.service.NotificationListener")
    for _ in range(int(60 * SLOW)):
        if re.search(r"Bound services:\{Service\[label=FrMacro", shell("dumpsys accessibility")):
            return
        time.sleep(1)
    raise SystemExit("El servicio de accesibilidad no arrancó:\n" + adb("logcat", "-d", "-t", "200"))


def double_volume():
    name = None
    for line in shell("getevent -lp").splitlines():
        if "add device" in line:
            name = line.split(": ")[-1].strip()
        elif "KEY_VOLUMEDOWN" in line:
            break
    event = lambda kind, code, value: struct.pack("<qqHHi", 0, 0, kind, code, value)
    (OUT / "volumen.bin").write_bytes(b"".join(event(1, 114, v) + event(0, 0, 0) for v in (1, 0, 1, 0)))
    adb("push", str(OUT / "volumen.bin"), "/data/local/tmp/v.bin")
    shell(f"cat /data/local/tmp/v.bin > {name}")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    server = http.server.HTTPServer(("127.0.0.1", int(os.environ.get("PUERTO", "8765"))), Server)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    install()
    print("Android", shell("getprop ro.build.version.release").strip(), flush=True)

    for tag, mode, pattern, seconds, *extra in [
        ("Clics", "botones", "cumplido=si", 60),
        ("Escribir", "botones", "escrito=si", 60),
        ("Imagen", "botones", "icono=si en 425,", 90),
        ("Color", "botones", "amarillo", 60),
        ("Ocr", "botones", r"(?s)ocr=.*CAB Ocr.*clics 0", 90),
        ("Paginas", "pages", "capturas=5", 180),
        ("Region", "pages", "capturas=5", 180),
        ("Quieta", "botones", "(?s)no se movió.*capturas=1", 120),
        ("Larga", "long", "(?s)Captura larga de .* px guardada\n.*hecho", 240),
        ("Bajar", "long", r"capturas=[67]\b", 240, "--ez", "anim", "true"),
        ("Lista", "long", r"capturas=([4-9]|1\d)\b", 240),
        ("Copiar", "long", "copiado", 180),
    ]:
        if sys.argv[2:] and tag not in sys.argv[2:]:
            continue
        page(tag, mode, *extra)
        expect(tag, pattern, seconds, since=tag)
        expect(f"{tag}-termina", f"✔ {tag}", 20, since=tag)

    page("Varios", "botones")
    expect("Varios", "varios 14 123 b7 200", 60, since="Varios")
    expect("Cerrar", "demo cerrada", 30)
    expect("Abrir", "reabierta=si", 40, since="Varios")

    shell(f"am start -n {PACKAGE}/.ui.RunActivity --es id Acceso")
    expect("Acceso", "acceso directo", 20)

    double_volume()
    expect("Volumen", "doble volumen", 20)
    shell("dumpsys battery set level 50; sleep 2; dumpsys battery set level 25")
    expect("Bateria", "bateria baja", 20)
    shell("dumpsys battery reset")
    shell("su 2000 cmd notification post -S bigtext -t Tienda t1 'Gran oferta hoy'")
    expect("Aviso", r"aviso Tienda\|Gran oferta hoy", 20)

    interface()
    check_files()

    crash = adb("logcat", "-d", "-b", "crash")
    if PACKAGE in crash:
        failures.append("cierre inesperado")
        print(crash[-3000:])
    if "NO DEBE SALIR" in log():
        failures.append("Condicion")
    print("\nFALLOS: " + ", ".join(failures) if failures else "\nTODO BIEN")
    sys.exit(bool(failures))


def interface():
    """Imágenes de las pantallas, para revisarlas a ojo."""
    page("nada", "botones")
    time.sleep(4 * SLOW)
    shot("1-boton")
    shell("input tap 48 548")
    time.sleep(3 * SLOW)
    shot("2-panel")
    # Coordenadas para 720x1280 a 320 ppp
    for name, command in [
        ("3-inicio", f"input keyevent 4; am start -n {PACKAGE}/.ui.MainActivity"),
        ("4-macros", "input tap 270 1210"),
        ("5-editor", "input tap 300 420"),
        ("6-acciones", f"am start -n {PACKAGE}/.ui.StepActivity --es role ACTION"),
        ("7-disparadores", f"am start -n {PACKAGE}/.ui.StepActivity --es role TRIGGER --activity-clear-task"),
    ]:
        shell(command)
        time.sleep(3 * SLOW)
        shot(name)


def check_files():
    time.sleep(3)
    adb("pull", "/sdcard/Pictures/FrMacro", str(OUT / "imagenes"))
    adb("pull", "/sdcard/Documents/FrMacro/todo.txt", str(OUT / "todo.txt"))
    lines = (OUT / "todo.txt").read_text().splitlines()
    rows = [line for line in lines if line.startswith("Fila")]
    ok = rows == [f"Fila numero {n} valor {n * n * 7}" for n in range(1, 61)] and lines.count("CAB Copiar") == 1
    print("BIEN  texto completo y sin repetir" if ok else f"MAL   texto copiado: {lines}")
    if not ok:
        failures.append("texto copiado")
    adb("pull", "/sdcard/Documents/FrMacro", str(OUT / "documentos"))
    pdfs = list((OUT / "documentos").rglob("*.pdf"))
    for pdf in pdfs:
        data = pdf.read_bytes()
        pages = int(re.search(rb"/Count (\d+)", data)[1]) if data.startswith(b"%PDF") and data.endswith(b"%%EOF\n") else 0
        print(f"BIEN  PDF de {pages} páginas" if pages in (6, 7) else f"MAL   PDF de {pages} páginas")
        if pages not in (6, 7):
            failures.append("PDF")
    if not pdfs and (not sys.argv[2:] or "Bajar" in sys.argv[2:]):
        failures.append("falta el PDF")
    for image in list((OUT / "imagenes").rglob("*Larga_*.png")):
        width, height = struct.unpack(">II", image.read_bytes()[16:24])
        ok = 5000 < height < 6200
        print("BIEN " if ok else "MAL  ", f"captura larga de {width}x{height}")
        if not ok:
            failures.append("tamaño de la captura larga")


main()
