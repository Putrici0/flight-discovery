"""Arranca Flight Discovery completo (backend Spring Boot + frontend Angular).

Uso:
    python start.py                      # arranca todo y abre el navegador
    python start.py --weather open-meteo # meteorologia real (por defecto: la de application.properties)
    python start.py --no-browser         # no abre el navegador

Funciona en Windows, macOS y Linux, y desde cualquier IDE (boton "Run").
Solo usa la libreria estandar de Python 3.8+. Requisitos del sistema:
Java 21, Maven (o el Maven incluido en .tools/) y Node.js 20+ con npm.

Los procesos quedan en segundo plano: el script termina cuando todo esta
listo. Para pararlo todo, ejecuta stop.py. Los logs se guardan en .run/.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import webbrowser
from pathlib import Path

ROOT = Path(__file__).resolve().parent
FRONTEND_DIR = ROOT / "frontend"
RUN_DIR = ROOT / ".run"
STATE_FILE = RUN_DIR / "processes.json"

BACKEND_PORT = 8080
FRONTEND_PORT = 4200
# Si 4200 lo usa otro proyecto (otro ng serve, por ejemplo), se prueba el siguiente libre.
FRONTEND_PORT_ATTEMPTS = 20
BACKEND_HEALTH_URL = f"http://localhost:{BACKEND_PORT}/api/health"
BACKEND_TIMEOUT_S = 240
FRONTEND_TIMEOUT_S = 300

IS_WINDOWS = os.name == "nt"


def info(msg: str) -> None:
    print(f"[flight-discovery] {msg}", flush=True)


def fail(msg: str) -> None:
    print(f"[flight-discovery] ERROR: {msg}", file=sys.stderr, flush=True)
    sys.exit(1)


# --------------------------------------------------------------------------- utilidades

def command_for(executable: str, *args: str) -> list[str]:
    """En Windows los .cmd/.bat necesitan pasar por cmd.exe."""
    if IS_WINDOWS and executable.lower().endswith((".cmd", ".bat")):
        return ["cmd.exe", "/c", executable, *args]
    return [executable, *args]


def find_maven() -> str | None:
    wrapper = ROOT / ("mvnw.cmd" if IS_WINDOWS else "mvnw")
    if wrapper.exists():
        return str(wrapper)
    found = shutil.which("mvn")
    if found:
        return found
    tools = ROOT / ".tools"
    if tools.is_dir():
        name = "mvn.cmd" if IS_WINDOWS else "mvn"
        for candidate in sorted(tools.glob(f"apache-maven-*/bin/{name}"), reverse=True):
            return str(candidate)
    return None


def port_in_use(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.settimeout(0.5)
        return sock.connect_ex(("127.0.0.1", port)) == 0


def pid_alive(pid: int) -> bool:
    if IS_WINDOWS:
        out = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/NH"],
                             capture_output=True, text=True).stdout
        return str(pid) in out
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return True


def http_ok(url: str) -> bool:
    try:
        with urllib.request.urlopen(url, timeout=2) as response:
            return 200 <= response.status < 500
    except (urllib.error.URLError, ConnectionError, OSError):
        return False


def tail(path: Path, lines: int = 25) -> str:
    try:
        content = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return ""
    return "\n".join(content[-lines:])


def launch(name: str, cmd: list[str], cwd: Path, log_path: Path) -> subprocess.Popen:
    log = open(log_path, "w", encoding="utf-8", errors="replace")
    kwargs: dict = {"cwd": str(cwd), "stdout": log, "stderr": subprocess.STDOUT, "stdin": subprocess.DEVNULL}
    if IS_WINDOWS:
        kwargs["creationflags"] = subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW
    else:
        kwargs["start_new_session"] = True  # grupo propio para poder parar todo el arbol
    info(f"Arrancando {name}: {' '.join(cmd)}")
    return subprocess.Popen(cmd, **kwargs)


def kill_tree(pid: int) -> None:
    if IS_WINDOWS:
        subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True)
    else:
        import signal
        try:
            os.killpg(pid, signal.SIGTERM)
        except OSError:
            pass


def wait_until_ready(name: str, url: str, process: subprocess.Popen, log_path: Path, timeout_s: int) -> bool:
    start = time.time()
    while time.time() - start < timeout_s:
        if process.poll() is not None:
            print(f"\n--- Ultimas lineas de {log_path.name} ---\n{tail(log_path)}\n", file=sys.stderr)
            info(f"{name} se ha detenido durante el arranque (codigo {process.returncode}).")
            return False
        if http_ok(url):
            info(f"{name} listo en {url} ({int(time.time() - start)} s)")
            return True
        time.sleep(2)
    print(f"\n--- Ultimas lineas de {log_path.name} ---\n{tail(log_path)}\n", file=sys.stderr)
    info(f"{name} no respondio en {timeout_s} s.")
    return False


def choose_frontend_port(requested: int | None) -> int:
    """Puerto pedido, o 4200, o el siguiente libre si otro programa ya lo usa."""
    if requested is not None:
        if port_in_use(requested):
            fail(f"El puerto {requested} (frontend) ya esta ocupado por otro programa.")
        return requested
    for port in range(FRONTEND_PORT, FRONTEND_PORT + FRONTEND_PORT_ATTEMPTS):
        if not port_in_use(port):
            if port != FRONTEND_PORT:
                info(f"El puerto {FRONTEND_PORT} esta ocupado por otro programa; el frontend usara el {port}.")
            return port
    fail(f"No hay ningun puerto libre entre {FRONTEND_PORT} y {FRONTEND_PORT + FRONTEND_PORT_ATTEMPTS - 1}.")


# --------------------------------------------------------------------------- principal

def main() -> None:
    parser = argparse.ArgumentParser(description="Arranca backend y frontend de Flight Discovery.")
    parser.add_argument("--weather", choices=["mock", "open-meteo"],
                        help="Proveedor meteorologico del backend (por defecto el de application.properties).")
    parser.add_argument("--no-browser", action="store_true", help="No abrir el navegador al terminar.")
    parser.add_argument("--frontend-port", type=int,
                        help=f"Puerto del frontend (por defecto {FRONTEND_PORT}, o el siguiente libre).")
    args = parser.parse_args()

    os.chdir(ROOT)
    RUN_DIR.mkdir(exist_ok=True)

    # 1. Ya en marcha?
    if STATE_FILE.exists():
        state = json.loads(STATE_FILE.read_text(encoding="utf-8"))
        alive = [p for p in state.get("processes", []) if pid_alive(p["pid"])]
        if alive:
            frontend_port = next((p["port"] for p in alive if p["name"] == "frontend"), FRONTEND_PORT)
            info("Flight Discovery ya esta en marcha. Ejecuta stop.py para pararlo.")
            info(f"Frontend: http://localhost:{frontend_port}   Backend: {BACKEND_HEALTH_URL}")
            return
        STATE_FILE.unlink()

    # 2. Requisitos
    if not shutil.which("java"):
        fail("No se encuentra 'java'. Instala Java 21 y asegurate de que esta en el PATH.")
    maven = find_maven()
    if not maven:
        fail("No se encuentra Maven. Instala Maven 3.9+ o anade el Maven Wrapper (mvnw) al proyecto.")
    npm = shutil.which("npm")
    if not npm:
        fail("No se encuentra 'npm'. Instala Node.js 20+.")

    if port_in_use(BACKEND_PORT):
        fail(f"El puerto {BACKEND_PORT} (backend) ya esta ocupado por otro programa. "
             f"Si es un Flight Discovery anterior, ejecuta 'python stop.py --force-ports'.")
    frontend_port = choose_frontend_port(args.frontend_port)
    frontend_url = f"http://localhost:{frontend_port}"

    # 3. Dependencias del frontend (solo la primera vez)
    if not (FRONTEND_DIR / "node_modules").is_dir():
        info("Instalando dependencias del frontend (npm install), solo la primera vez...")
        result = subprocess.run(command_for(npm, "install"), cwd=str(FRONTEND_DIR))
        if result.returncode != 0:
            fail("npm install ha fallado.")

    # 4. Arranque
    backend_cmd = command_for(maven, "spring-boot:run")
    if IS_WINDOWS:
        # Java usa su propio almacen de certificados. En Windows, antivirus o proxies que
        # inspeccionan HTTPS instalan su certificado raiz solo en el almacen del sistema, y
        # entonces las llamadas a AviationWeather/Open-Meteo fallan con "unable to find valid
        # certification path". Usar el almacen de Windows lo resuelve sin desactivar TLS.
        backend_cmd.append("-Dspring-boot.run.jvmArguments=-Djavax.net.ssl.trustStoreType=Windows-ROOT")
    if args.weather:
        backend_cmd.append(f"-Dspring-boot.run.arguments=--weather.provider={args.weather}")
    backend_log = RUN_DIR / "backend.log"
    frontend_log = RUN_DIR / "frontend.log"

    backend = launch("backend", backend_cmd, ROOT, backend_log)
    frontend = launch("frontend", command_for(npm, "start", "--", "--port", str(frontend_port)),
                      FRONTEND_DIR, frontend_log)

    STATE_FILE.write_text(json.dumps({
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "processes": [
            {"name": "backend", "pid": backend.pid, "port": BACKEND_PORT, "log": str(backend_log)},
            {"name": "frontend", "pid": frontend.pid, "port": frontend_port, "log": str(frontend_log)},
        ],
    }, indent=2), encoding="utf-8")

    # 5. Esperar a que respondan
    info("Esperando a que todo arranque (la primera vez puede tardar varios minutos)...")
    ok = (wait_until_ready("Backend", BACKEND_HEALTH_URL, backend, backend_log, BACKEND_TIMEOUT_S)
          and wait_until_ready("Frontend", frontend_url, frontend, frontend_log, FRONTEND_TIMEOUT_S))
    if not ok:
        info("Parando lo que se haya arrancado...")
        kill_tree(backend.pid)
        kill_tree(frontend.pid)
        STATE_FILE.unlink(missing_ok=True)
        fail(f"El arranque ha fallado. Revisa los logs en {RUN_DIR}.")

    info("Flight Discovery esta en marcha.")
    info(f"  Aplicacion: {frontend_url}")
    info(f"  API:        {BACKEND_HEALTH_URL}")
    info(f"  Logs:       {RUN_DIR}")
    info("Para pararlo todo: python stop.py")
    if not args.no_browser:
        webbrowser.open(frontend_url)


if __name__ == "__main__":
    main()
