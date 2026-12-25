"""Offline Codex stdio handshake in a fresh, unprivileged guest home."""
import json
import subprocess


def request(server, seq, method, params):
    message = {"method": method, "params": params}
    if seq is not None:
        message["id"] = seq
    server.stdin.write(json.dumps(message) + "\n")
    server.stdin.flush()
    if seq is None:
        return
    for line in server.stdout:
        reply = json.loads(line)
        if reply.get("id") == seq:
            if "error" in reply:
                raise RuntimeError(f"{method} failed")
            return reply["result"]
    raise RuntimeError(f"no reply to {method}")


def check(server):
    client = {"name": "emocio_lab", "title": "Emocio", "version": "0.1"}
    info = request(server, 1, "initialize", {"clientInfo": client})
    if not info.get("userAgent"):
        raise RuntimeError("missing Codex server identity")
    request(server, None, "initialized", {})
    account = request(server, 2, "account/read", {"refreshToken": False})
    if "account" not in account or account["account"] is not None:
        raise RuntimeError("expected an empty lab profile")


if __name__ == "__main__":
    with subprocess.Popen(["codex", "app-server"], text=True, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as process:
        try:
            check(process)
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
