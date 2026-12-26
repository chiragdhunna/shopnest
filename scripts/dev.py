"""Runs ShopNest on one computer, for free, without Docker.

    python scripts/dev.py up                 start everything (Ctrl+C stops it)
    python scripts/dev.py code approver.one  print a staff member's current 6-digit code
    python scripts/dev.py reset              delete the local demo database

Needs Java 17+, Node 20+ and Python 3.11+. Ollama is optional: without it the chatbot uses keyword rules.
Generated secrets, data and logs live in .local/, which git ignores.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import secrets
import shutil
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCAL = ROOT / ".local"
ENV_FILE = LOCAL / "dev.env"
BACKEND, CHATBOT, FRONTEND = ROOT / "backend", ROOT / "chatbot", ROOT / "frontend"
WINDOWS = os.name == "nt"
JAR = BACKEND / "target" / "shopnest-backend.jar"
DB_PORT = 5455
PREFERRED_MODELS = ("qwen3:4b-instruct-2507-q4_K_M", "qwen3:4b", "llama3.2:3b")

SECRETS = (
    "SHOPNEST_API_DB_PASSWORD", "SHOPNEST_WORKER_DB_PASSWORD", "SHOPNEST_GATEWAY_DB_PASSWORD",
    "SHOPNEST_POLICY_SIGNING_KEY", "SHOPNEST_GATEWAY_CAPTURE_KEY", "SHOPNEST_GATEWAY_REFUND_KEY",
    "SHOPNEST_GATEWAY_READ_KEY", "SHOPNEST_GATEWAY_SIMULATION_KEY", "SHOPNEST_WEBHOOK_SECRET",
    "SHOPNEST_CHATBOT_TOKEN", "SHOPNEST_DEMO_TOTP_SEED", "SHOPNEST_DEMO_PASSWORD",
)
# Each process is given only the secrets it needs. Only the worker (and the provider itself) gets the refund key.
NEEDS = {
    "migrate": ("API_DB_PASSWORD", "WORKER_DB_PASSWORD", "GATEWAY_DB_PASSWORD", "POLICY_SIGNING_KEY", "DEMO_PASSWORD", "DEMO_TOTP_SEED"),
    "gateway": ("GATEWAY_DB_PASSWORD", "GATEWAY_CAPTURE_KEY", "GATEWAY_REFUND_KEY", "GATEWAY_READ_KEY", "GATEWAY_SIMULATION_KEY", "WEBHOOK_SECRET"),
    "api": ("API_DB_PASSWORD", "POLICY_SIGNING_KEY", "GATEWAY_CAPTURE_KEY", "GATEWAY_SIMULATION_KEY", "WEBHOOK_SECRET", "CHATBOT_TOKEN"),
    "worker": ("WORKER_DB_PASSWORD", "POLICY_SIGNING_KEY", "GATEWAY_REFUND_KEY", "GATEWAY_READ_KEY"),
    "chatbot": ("CHATBOT_TOKEN",),
}


def load_secrets() -> dict[str, str]:
    LOCAL.mkdir(exist_ok=True)
    known = {}
    if ENV_FILE.exists():
        known = dict(line.split("=", 1) for line in ENV_FILE.read_text().splitlines() if "=" in line)
    missing = [name for name in SECRETS if name not in known]
    for name in missing:
        known[name] = secrets.token_urlsafe(9 if name == "SHOPNEST_DEMO_PASSWORD" else 32)
    if missing:
        ENV_FILE.write_text("".join(f"{k}={v}\n" for k, v in known.items()))
    return known


def environment(role: str, values: dict[str, str]) -> dict[str, str]:
    clean = {k: v for k, v in os.environ.items() if not k.startswith("SHOPNEST_")}
    clean.update({f"SHOPNEST_{n}": values[f"SHOPNEST_{n}"] for n in NEEDS.get(role, ())})
    clean["PYTHONUTF8"] = "1"
    return clean


def tool(name: str) -> str:
    found = shutil.which(name)
    if not found:
        sys.exit(f"{name} was not found. Install it and try again.")
    return found


def run(command: list[str], cwd: Path) -> None:
    if subprocess.run(command, cwd=cwd).returncode != 0:
        sys.exit(f"This step failed: {' '.join(command)}")


def maven(*arguments: str) -> None:
    wrapper = BACKEND / ("mvnw.cmd" if WINDOWS else "mvnw")
    run([str(wrapper), "-q", "-B", *arguments], BACKEND)


def prepare() -> Path:
    """Builds whatever is missing or older than its source, and returns the chatbot's Python."""
    sources = [BACKEND / "pom.xml", *(BACKEND / "src").rglob("*.*")]
    if not JAR.exists() or JAR.stat().st_mtime < max(p.stat().st_mtime for p in sources):
        print("Building the backend")
        maven("package", "-DskipTests")
        maven("dependency:build-classpath", "-Dmdep.outputFile=target/classpath.txt")
    python = CHATBOT / ".venv" / ("Scripts/python.exe" if WINDOWS else "bin/python")
    if not python.exists():
        print("Installing the chatbot")
        run([sys.executable, "-m", "venv", ".venv"], CHATBOT)
        run([str(python), "-m", "pip", "install", "-q", "-r", "requirements-dev.txt"], CHATBOT)
    if not (FRONTEND / "node_modules").exists():
        print("Installing the frontend")
        run([tool("npm"), "ci", "--no-fund", "--no-audit"], FRONTEND)
    return python


def local_model() -> str:
    if "SHOPNEST_MODEL" in os.environ:
        return os.environ["SHOPNEST_MODEL"]
    try:
        with urllib.request.urlopen("http://127.0.0.1:11434/api/tags", timeout=2) as response:
            installed = {m["name"] for m in json.load(response)["models"]}
    except (OSError, ValueError):
        return ""
    return next((m for m in PREFERRED_MODELS if m in installed), "")


class Stack:
    def __init__(self) -> None:
        self.running: list[tuple[str, subprocess.Popen]] = []
        (LOCAL / "logs").mkdir(parents=True, exist_ok=True)

    def start(self, name: str, command: list[str], cwd: Path, env: dict[str, str], **options) -> subprocess.Popen:
        log = (LOCAL / "logs" / f"{name}.log").open("w", encoding="utf-8")
        process = subprocess.Popen(command, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT, **options)
        self.running.append((name, process))
        return process

    def wait_for(self, name: str, ready, seconds: int = 120) -> None:
        process = dict(self.running)[name]
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            if process.poll() is not None:
                break
            if ready():
                print(f"  {name} is ready")
                return
            time.sleep(0.4)
        raise RuntimeError(f"{name} did not start. See .local/logs/{name}.log")

    def stop(self) -> None:
        for name, process in reversed(self.running):
            if process.poll() is None:
                if name == "postgres":
                    process.stdin.close()  # Asks PostgreSQL for a clean shutdown.
                else:
                    process.terminate()
        for _, process in self.running:
            try:
                process.wait(20)
            except subprocess.TimeoutExpired:
                process.kill()


def answers(url: str):
    def check() -> bool:
        try:
            with urllib.request.urlopen(url, timeout=2) as response:
                return response.status == 200
        except urllib.error.HTTPError as error:
            return error.code < 500 and error.code != 404
        except OSError:
            return False
    return check


def says(name: str, text: str):
    return lambda: text in (LOCAL / "logs" / f"{name}.log").read_text(encoding="utf-8", errors="replace")


def stop_leftover_database() -> None:
    """If the terminal was closed instead of Ctrl+C, PostgreSQL can outlive it. Stops only our own copy."""
    pid_file = LOCAL / "pgdata" / "postmaster.pid"
    if not pid_file.exists():
        return
    pid = pid_file.read_text().split()[0]
    listing = ["tasklist", "/FI", f"PID eq {pid}", "/NH"] if WINDOWS else ["ps", "-p", pid, "-o", "comm="]
    if "postgres" in subprocess.run(listing, capture_output=True, text=True).stdout.lower():
        print("Stopping a database left over from last time")
        # PostgreSQL replays its log on the next start, so nothing committed is lost.
        subprocess.run(["taskkill", "/PID", pid, "/T", "/F"] if WINDOWS else ["kill", "-INT", pid], capture_output=True)
        time.sleep(2)
    pid_file.unlink(missing_ok=True)


def up() -> None:
    values = load_secrets()
    stop_leftover_database()
    java, node = tool("java"), tool("node")
    python = prepare()
    model = local_model()
    stack = Stack()
    light = [java, "-Xmx256m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1"]

    def role(name: str) -> list[str]:
        return [*light, "-jar", str(JAR), f"--spring.profiles.active={name}"]

    try:
        print("Starting ShopNest")
        classpath = os.pathsep.join([str(BACKEND / "target" / "test-classes"), (BACKEND / "target" / "classpath.txt").read_text().strip()])
        stack.start("postgres", [*light, "-cp", classpath, "dev.shopnest.LocalPostgres", str(LOCAL / "pgdata"), str(DB_PORT)],
                    BACKEND, environment("postgres", values), stdin=subprocess.PIPE)
        stack.wait_for("postgres", says("postgres", "LOCAL POSTGRES READY"))
        migrate = stack.start("migrate", role("migrate"), BACKEND, environment("migrate", values))
        if migrate.wait(120) != 0:
            raise RuntimeError("Database setup failed. See .local/logs/migrate.log")
        stack.start("gateway", role("gateway"), BACKEND, environment("gateway", values))
        stack.start("api", role("api"), BACKEND, environment("api", values))
        stack.start("worker", role("worker"), BACKEND, environment("worker", values))
        chatbot = environment("chatbot", values) | {"SHOPNEST_MODEL": model}
        stack.start("chatbot", [str(python), "-m", "uvicorn", "app.main:app", "--port", "8001", "--no-access-log"], CHATBOT, chatbot)
        stack.start("frontend", [node, "node_modules/vite/bin/vite.js"], FRONTEND, environment("frontend", values))
        stack.wait_for("gateway", says("gateway", "Started ShopNestApplication"))
        stack.wait_for("api", answers("http://127.0.0.1:8080/api/products"))
        stack.wait_for("worker", says("worker", "Started ShopNestApplication"))
        stack.wait_for("chatbot", answers("http://127.0.0.1:8001/health"))
        stack.wait_for("frontend", answers("http://localhost:5173/"))
        print(f"\nShop:   http://localhost:5173\nStaff:  http://localhost:5173/staff\nModel:  {model or 'keyword rules (no local model found)'}")
        print("The demo password is SHOPNEST_DEMO_PASSWORD in .local/dev.env. Press Ctrl+C to stop.", flush=True)
        while True:
            for name, process in stack.running:
                if name != "migrate" and process.poll() is not None:
                    raise RuntimeError(f"{name} stopped. See .local/logs/{name}.log")
            time.sleep(1)
    except KeyboardInterrupt:
        print("\nStopping")
    except RuntimeError as error:
        sys.exit(str(error))
    finally:
        stack.stop()


def current_code(username: str) -> str:
    seed = load_secrets()["SHOPNEST_DEMO_TOTP_SEED"]
    secret = bytes.fromhex(hmac.new(seed.encode(), username.encode(), hashlib.sha256).hexdigest()[:40])
    mac = hmac.new(secret, struct.pack(">Q", int(time.time() // 30)), hashlib.sha1).digest()
    offset = mac[-1] & 15
    value = struct.unpack(">I", mac[offset:offset + 4])[0] & 0x7FFFFFFF
    return f"{value % 1_000_000:06d}"


def reset() -> None:
    if answers("http://127.0.0.1:8080/api/products")():
        sys.exit("ShopNest is still running. Stop it first.")
    stop_leftover_database()
    if (LOCAL / "pgdata").exists():
        shutil.rmtree(LOCAL / "pgdata")
    print("The demo database was deleted. The next start creates a new one.")


if __name__ == "__main__":
    match sys.argv[1:]:
        case ["up"]:
            up()
        case ["code", username]:
            print(f"{current_code(username)}  (new code in {30 - int(time.time() % 30)}s)")
        case ["reset"]:
            reset()
        case _:
            sys.exit(__doc__)
