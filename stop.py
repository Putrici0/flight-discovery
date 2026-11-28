"""Detiene Flight Discovery (backend y frontend) arrancado con start.py.

Uso:
    python stop.py                # para los procesos lanzados por start.py
    python stop.py --force-ports  # ademas libera el puerto 8080 y el del frontend
                                  # (4200 o el que usara start.py) aunque no los haya
                                  # arrancado start.py (cuidado: cierra cualquier
                                  # programa que este usando esos puertos)

Funciona en Windows, macOS y Linux, y desde cualquier IDE (boton "Run").
Solo usa la libreria estandar de Python 3.8+.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
STATE_FILE = ROOT / ".run" / "processes.json"
PORTS = (8080, 4200)
IS_WINDOWS = os.name == "nt"


def info(msg: str) -> None:
    print(f"[flight-discovery] {msg}", flush=True)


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


def kill_tree(pid: int) -> None:
    """Para el proceso y todos sus hijos (Maven -> Java, npm -> node)."""
    if IS_WINDOWS:
        subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True)
        return
    try:
        os.killpg(pid, signal.SIGTERM)
    except OSError:
        try:
            os.kill(pid, signal.SIGTERM)
        except OSError:
            return
    for _ in range(20):
        if not pid_alive(pid):
            return
        time.sleep(0.5)
    try:
        os.killpg(pid, signal.SIGKILL)
    except OSError:
        try:
            os.kill(pid, signal.SIGKILL)
        except OSError:
            pass


def pids_listening_on(port: int) -> set[int]:
    pids: set[int] = set()
    if IS_WINDOWS:
        out = subprocess.run(["netstat", "-ano", "-p", "TCP"], capture_output=True, text=True).stdout
        for line in out.splitlines():
            parts = line.split()
            if len(parts) >= 5 and parts[3].upper() in ("LISTENING", "ESCUCHANDO") \
                    and re.search(rf":{port}$", parts[1]):
                pids.add(int(parts[4]))
    elif shutil.which("lsof"):
        out = subprocess.run(["lsof", "-t", f"-iTCP:{port}", "-sTCP:LISTEN"],
                             capture_output=True, text=True).stdout
        pids.update(int(p) for p in out.split() if p.isdigit())
    elif shutil.which("fuser"):
        out = subprocess.run(["fuser", f"{port}/tcp"], capture_output=True, text=True).stdout
        pids.update(int(p) for p in out.split() if p.isdigit())
    pids.discard(0)
    return pids


def wait_ports_free(ports, timeout_s: int = 20) -> list[int]:
    end = time.time() + timeout_s
    busy = [p for p in ports if port_in_use(p)]
    while busy and time.time() < end:
        time.sleep(1)
        busy = [p for p in ports if port_in_use(p)]
    return busy


def main() -> None:
    parser = argparse.ArgumentParser(description="Detiene backend y frontend de Flight Discovery.")
    parser.add_argument("--force-ports", action="store_true",
                        help="Cierra cualquier proceso que escuche en el puerto 8080 y en el del frontend.")
    args = parser.parse_args()

    stopped_any = False
    # Solo se vigilan los puertos que uso start.py: otro proyecto puede estar en 4200.
    ports = [8080]
    if STATE_FILE.exists():
        state = json.loads(STATE_FILE.read_text(encoding="utf-8"))
        ports = sorted({proc["port"] for proc in state.get("processes", []) if proc.get("port")}) or ports
        for proc in state.get("processes", []):
            pid, name = proc["pid"], proc["name"]
            if pid_alive(pid):
                info(f"Parando {name} (PID {pid})...")
                kill_tree(pid)
                stopped_any = True
            else:
                info(f"{name} ya no estaba en marcha.")
        STATE_FILE.unlink(missing_ok=True)
    else:
        info("No hay registro de procesos arrancados con start.py.")

    if args.force_ports:
        if len(ports) == 1:
            ports = list(PORTS)
        for port in ports:
            for pid in pids_listening_on(port):
                info(f"Cerrando el proceso {pid} que usa el puerto {port}...")
                kill_tree(pid)
                stopped_any = True

    busy = wait_ports_free(ports) if stopped_any else [p for p in ports if port_in_use(p)]
    if busy:
        ports = ", ".join(str(p) for p in busy)
        info(f"Atencion: los puertos {ports} siguen ocupados. "
             f"Si no los usa otro programa tuyo, ejecuta: python stop.py --force-ports")
        sys.exit(1)
    info("Flight Discovery detenido." if stopped_any else "No habia nada que parar.")


if __name__ == "__main__":
    main()
