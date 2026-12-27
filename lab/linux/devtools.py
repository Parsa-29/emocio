"""Prepare an active Emocio guest project with reviewed tooling."""
import argparse
import json
import os
from pathlib import Path
import pwd
import shutil
import stat
import subprocess
import tomllib
import warnings


JS_LOCKS = {"package-lock.json": "npm", "pnpm-lock.yaml": "pnpm", "bun.lock": "bun",
            "bun.lockb": "bun", "yarn.lock": "yarn"}
# Only these fixed commands may run after review in the unprivileged guest.
RESTORE = {
    "npm": ["npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund"],
    "uv": ["uv", "sync", "--no-config", "--frozen", "--no-install-project", "--no-build",
           "--no-python-downloads"],
}
COMPOSE = {"compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml"}
MANIFESTS = {"package.json", "pyproject.toml", "requirements.txt", "uv.lock", "go.mod",
             "Cargo.toml", "Cargo.lock", "index.html", *JS_LOCKS, *COMPOSE}
TEMPLATES = {
    "web": ("index.html", """<!doctype html>
<html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Emocio preview</title>
<style>
body { background: #111c2b; color: #f6f6f3; font: 18px/1.6 system-ui; margin: 10%; }
b { color: #77edc5; } h1 { line-height: 1.15; }
</style>
<main><b>Emocio</b><h1>Your preview is ready.</h1>
<p>Edit index.html and save to see your changes here.</p></main></html>
"""),
    "python": ("main.py", 'print("Emocio ready")\n'),
    "node": ("main.js", 'console.log("Emocio ready")\n'),
}


def read_text(path):
    limit = 2 * 1024 * 1024
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > limit:
            raise ValueError
        data = stream.read(limit + 1)
        if len(data) != info.st_size or b"\0" in data:
            raise ValueError
        return data.decode()


def check_file(path):
    text = read_text(path)
    if path.suffix == ".py":
        with warnings.catch_warnings():
            warnings.simplefilter("error", SyntaxWarning)
            compile(text, path.name, "exec")
    elif path.suffix == ".json":
        obj = json.loads(text)
        if not isinstance(obj, dict):
            raise ValueError
        if path.name == "package-lock.json":
            packages = obj.get("packages")
            if obj.get("lockfileVersion") not in (2, 3) or not isinstance(packages, dict):
                raise ValueError
            for name, item in packages.items():
                if name and (not isinstance(item, dict) or item.get("link")
                             or not str(item.get("resolved")).startswith("https://registry.npmjs.org/")
                             or not item.get("integrity")):
                    raise ValueError
    elif path.suffix == ".toml" or path.name in ("uv.lock", "Cargo.lock"):
        document = tomllib.loads(text)
        if path.name == "uv.lock":
            packages = document.get("package")
            if not isinstance(packages, list) or not packages:
                raise ValueError
            for item in packages:
                if not isinstance(item, dict) or item.get("source") not in (
                        {"registry": "https://pypi.org/simple"}, {"editable": "."}, {"virtual": "."}):
                    raise ValueError


def inspect_project(project):
    required = set()
    checked, blockers, managers = [], [], []
    names = set()
    for entry in project.iterdir():
        if entry.name in MANIFESTS or entry.suffix in (".py", ".js", ".mjs", ".cjs"):
            names.add(entry.name)
        if len(names) > 256:
            raise ValueError("too many top-level files")
    for name in sorted(names):
        try:
            check_file(project / name)
            checked.append(name)
        except (OSError, ValueError, SyntaxError, RecursionError):
            blockers.append("unsafe, invalid or unsupported file " + name)
    js = sorted(names.intersection(JS_LOCKS))
    if js or "package.json" in names or any(n.endswith((".js", ".mjs", ".cjs")) for n in names):
        required.add("node")
    if len(js) > 1:
        blockers.append("conflicting JS lockfiles")
    elif js:
        if "package.json" not in names:
            blockers.append("missing package.json")
        managers.append(JS_LOCKS[js[0]])
    elif "package.json" in names:
        blockers.append("review missing JS lockfile")
    if "pyproject.toml" in names or "requirements.txt" in names or any(n.endswith(".py") for n in names):
        required.add("python3")
    if "uv.lock" in names:
        managers.append("uv")
        if "pyproject.toml" not in names:
            blockers.append("missing pyproject.toml")
    elif "requirements.txt" in names or "pyproject.toml" in names:
        blockers.append("review Python dependencies without uv.lock")
    if "Cargo.toml" in names:
        required.update(("cargo", "rustc"))
    if "go.mod" in names:
        required.add("go")
    if names.intersection(COMPOSE):
        blockers.append("Docker Compose requires manual setup")
    for tool in managers:
        if tool not in RESTORE:
            blockers.append(tool + " requires manual restore")
    protected = {"npm": "node_modules", "uv": ".venv"}
    already_present = [protected[m] for m in managers if m in protected and
                       os.path.lexists(project / protected[m])]
    if managers:
        for config in (".npmrc", "npm-shrinkwrap.json", ".pnpmfile.cjs", ".python-version", "uv.toml"):
            if os.path.lexists(project / config):
                blockers.append("review local override " + config)
    required.update(managers)
    missing = sorted(name for name in required if not shutil.which(name))
    package = {"node": "nodejs", "rustc": "rust"}
    steps = ["emocio install " + package.get(name, name) + " --confirm"
             for name in missing if name != "yarn"]
    if managers and not blockers and not already_present:
        steps.append("emocio dev restore --confirm")
    return dict(required=sorted(required), missing=missing, steps=steps, checked=checked,
                blockers=blockers, preserved=already_present,
                restore=managers if not blockers and not already_present else [])


def is_project_user():
    return (Path(__file__) == Path("/run/emocio/devtools.py") and os.geteuid() != 0
            and os.geteuid() == pwd.getpwnam("acproject").pw_uid)


def restore(report, project):
    if not is_project_user() or report["missing"] or report["blockers"] or not report["restore"]:
        raise ValueError
    for name in report["restore"]:
        subprocess.run(RESTORE[name], cwd=project, check=True, stdin=subprocess.DEVNULL,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=300)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action")
    actions.add_parser("verify")
    init = actions.add_parser("init")
    init.add_argument("template", choices=TEMPLATES)
    for action in (init, actions.add_parser("restore")):
        action.add_argument("--confirm", action="store_true")
    args = parser.parse_args()
    project = Path.cwd()
    if args.action in ("init", "restore") and not args.confirm:
        print(json.dumps({"error": "Review the project and repeat with --confirm."}))
        return 1
    if args.action == "init":
        if any(p.name != ".git" for p in project.iterdir()):
            raise ValueError
        name, source = TEMPLATES[args.template]
        with (project / name).open("x", encoding="utf-8") as dest:
            dest.write(source)
    report = inspect_project(project)
    if args.action == "restore":
        restore(report, project)
        report["restored"] = report["restore"]
    print(json.dumps(report, sort_keys=True))
    incomplete = report["missing"] or report["blockers"] or not report["checked"]
    return int(args.action == "verify" and bool(incomplete))


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, subprocess.SubprocessError):
        print(json.dumps({"error": "Check project files and permissions. Use an empty project for init and a reviewed lockfile for guest restore."}))
        raise SystemExit(1)
