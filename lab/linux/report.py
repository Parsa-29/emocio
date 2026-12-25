"""Reduce a complete local VM serial transcript to the debug app's five lines."""
from pathlib import Path
import re
import sys

MARKERS = {
    "boot": r"LAB BOOT aarch64 6\.12\.123-0-virt",
    "commit": r"LAB COMMIT [0-9a-f]{40}",
    "git_failed": "LAB GIT_FAILED",
    "engine": r"LAB ENGINE 28\.3\.3",
    "red": "LAB RED FAIL 10000 expected=0 got=500",
    "green": "LAB GREEN PASS 6",
    "docker_failed": "LAB DOCKER_FAILED",
    "cli": r"LAB CLI codex-cli 0\.180\.0",
    "cli_failed": "LAB CLI_FAILED",
    "rpc": "LAB RPC initialized signed-out",
    "rpc_failed": "LAB RPC_FAILED",
    "end": "LAB END",
}


def summarize(text):
    seen = []
    for line in text.splitlines():
        if not line.startswith("LAB "):
            continue
        key = next((k for k, pattern in MARKERS.items() if re.fullmatch(pattern, line)), None)
        if key is None or key in seen:
            raise ValueError("unknown or duplicate lab result")
        seen.append(key)
    if (not seen or seen[0] != "boot" or seen[-1] != "end"
            or seen != [k for k in MARKERS if k in seen]):
        raise ValueError("incomplete or out-of-order VM results")

    def status(name, *required, passed="pass"):
        if name + "_failed" in seen:
            if required[-1] in seen:
                raise ValueError("conflicting lab results")
            return "failed"
        return passed if all(key in seen for key in required) else "untested"

    git = status("git", "commit")
    docker = status("docker", "engine", "red", "green")
    codex = status("cli", "cli", passed="cli")
    if "rpc" in seen or "rpc_failed" in seen:
        if codex != "cli" or ("rpc" in seen and "rpc_failed" in seen):
            raise ValueError("inconsistent server result")
        if "rpc" in seen:
            codex = "server"
    return f"emocio-lab-v1\nlinux=pass\ngit={git}\ndocker={docker}\ncodex={codex}\n"


if __name__ == "__main__":
    print(summarize(Path(sys.argv[1]).read_text()), end="")
