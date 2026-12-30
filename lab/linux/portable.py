"""Verified transfers from the guest's private inbox. Run as the project user."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import stat
import sys

# Isolated Python intentionally omits the working directory. Only import
# siblings copied from the runtime, never modules in the selected project.
sys.path.insert(0, str(Path(__file__).resolve().parent))
import harness
import project_sync


def sha(data):
    return None if data is None else hashlib.sha256(data).hexdigest()


def backup(approve, skills):
    """Review eligible text, with no contents in the preview and no deep traversal."""
    files, excluded, inspected = {}, 0, 0

    def visit(folder, prefix=""):
        nonlocal excluded, inspected
        with os.scandir(folder) as entries:
            for item in entries:
                inspected += 1
                harness.require(inspected <= 4096, "Too many entries. Use a selected snapshot.")
                path = prefix + item.name
                try:
                    project_sync.validate(path, None)
                    if re.search(r"(?i)(?:^|[._-])(?:dotenv|env|log|logs|sqlite|db)(?:[._-]|$)", item.name):
                        raise ValueError()
                    if item.is_dir(follow_symlinks=False):
                        subdir = os.open(item.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_DIRECTORY,
                                         dir_fd=folder)
                    else:
                        if not item.is_file(follow_symlinks=False):
                            raise ValueError()
                        data = project_sync.selected(path)
                        if data is None:
                            raise ValueError()
                        project_sync.validate(path, data)
                        if re.search(rb"://[^/\s]+@", data):
                            raise ValueError()
                        subdir = None
                except (OSError, ValueError):
                    excluded += 1
                    continue
                if subdir is not None:
                    try:
                        visit(subdir, path + "/")
                    finally:
                        os.close(subdir)
                else:
                    files[path] = data
                    harness.require(len(files) <= 64 and sum(map(len, files.values())) <= 262144,
                                    "Snapshot limit exceeded. Choose files with emocio snapshot.")

    if skills:
        selected, report = harness.discover(Path.cwd(), [], with_references=True)
        harness.require(selected and not report["errors"], "Review the harness selection first.")
        files = {"payload/" + sha(data) + ".txt": data for data in selected.values()}
        files["harness.json"] = harness.manifest(selected)
    else:
        root = os.open(".", os.O_RDONLY | os.O_DIRECTORY)
        try:
            visit(root)
        finally:
            os.close(root)
    harness.require(files, "No eligible text files.")
    harness.check_names(files)
    wire = project_sync.encode(files)
    digest = sha(wire)
    review = dict(project=Path.cwd().name, sha256=digest, excluded=excluded,
                  files={p: sha(data) for p, data in files.items()})
    if skills:
        review["destinations"] = sorted(selected)
    review["approval"] = sha(harness.encoded(review))
    if approve is not None:
        harness.require(approve == review["approval"], "Backup review expired.")
    print(json.dumps(review, sort_keys=True), flush=True)
    if approve is not None:
        print("\x1b]7717;" + digest + ";" + wire.decode("ascii") + "\x07", flush=True)


def import_harness(inbox, approve):
    project = Path.cwd()
    compatibility = harness.compatibility(harness.verify(inbox))
    args = argparse.Namespace(command="import", source=inbox, destination=project,
                              apply=approve, allow_delete=False, diff=False)
    result = harness.run(args)
    if approve is not None:
        harness.require(not result["conflicts"], "Resolve conflicts and review again.")
        args.command = "check"
        harness.run(args)
    return {**compatibility, **result, "project": project.name}


def load_stage(inbox):
    manifest = harness.parse(harness.read(harness.child(inbox, "sync.json")))
    harness.require(set(manifest) == {"version", "files"} and type(manifest["version"]) is int
                    and manifest["version"] == 1)
    rows = manifest["files"]
    harness.require(isinstance(rows, dict) and 1 <= len(rows) <= 64)
    expected, result, names = {}, {}, set()
    payload = harness.child(inbox, "payload")
    for name, row in rows.items():
        project_sync.validate(name, None)
        harness.require(isinstance(row, list) and len(row) == 2)
        before, after = row
        for pin in row:
            harness.require(pin is None or re.fullmatch("[a-f0-9]{64}", pin))
        # The baseline already contained every selected path. Creation needs
        # a fresh baseline, and a deletion on the guest can never be undone here.
        harness.require(before is not None or after is None)
        expected[name] = before
        if after is None:
            result[name] = None
        else:
            filename = after + ".txt"
            names.add(filename)
            file = harness.child(payload, filename)
            with os.fdopen(os.open(file, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as src:
                info = os.fstat(src.fileno())
                harness.require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= 262144)
                data = src.read(262145)
            harness.require(len(data) == info.st_size and sha(data) == after)
            project_sync.validate(name, data)
            result[name] = data
            harness.require(sum(len(v or b"") for v in result.values()) <= 262144)
    harness.check_names(rows)
    harness.require({p.name for p in inbox.iterdir()} == ({"sync.json", "payload"} if names else {"sync.json"}))
    if names:
        harness.require({p.name for p in payload.iterdir()} == names)
    return expected, result


def replace_existing(name, before, data):
    """Pin all parent directories and quarantine the prior inode before publication."""
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_DIRECTORY
    folder = os.open(".", flags)
    try:
        *parents, leaf = name.split("/")
        for parent in parents:
            child = os.open(parent, flags, dir_fd=folder)
            os.close(folder)
            folder = child
        previous = os.stat(leaf, dir_fd=folder, follow_symlinks=False)
        harness.require(stat.S_ISREG(previous.st_mode) and previous.st_nlink == 1,
                        "Sync review expired.")
        temp = ".emocio-sync-" + secrets.token_hex(16)
        original = temp + ".previous"
        if data is not None:
            fd = os.open(temp, os.O_CREAT | os.O_WRONLY | os.O_EXCL, 0o600, dir_fd=folder)
        try:
            if data is not None:
                with os.fdopen(fd, "wb") as out:
                    out.write(data)
                    # Only an existing file can supply execute bits. Ignore any
                    # host permissions, special bits and access by other users.
                    mode = 0o660 if harness.SHARED_PROJECT else 0o600
                    os.fchmod(out.fileno(), mode | (previous.st_mode & 0o110))
                    out.flush()
                    os.fsync(out.fileno())
            os.rename(leaf, original, src_dir_fd=folder, dst_dir_fd=folder)
            try:
                fd = os.open(original, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=folder)
                with os.fdopen(fd, "rb") as src:
                    info = os.fstat(src.fileno())
                    harness.require(os.path.samestat(previous, info) and info.st_nlink == 1
                                    and previous.st_mode == info.st_mode
                                    and sha(src.read(262145)) == before, "Sync review expired.")
                if data is not None:
                    os.link(temp, leaf, src_dir_fd=folder, dst_dir_fd=folder, follow_symlinks=False)
            except Exception:
                # If a concurrent writer recreated the name, leave both versions.
                os.link(original, leaf, src_dir_fd=folder, dst_dir_fd=folder, follow_symlinks=False)
                os.unlink(original, dir_fd=folder)
                raise
            os.unlink(original, dir_fd=folder)
        finally:
            if data is not None:
                os.unlink(temp, dir_fd=folder)
    finally:
        os.close(folder)


def synchronize(inbox, approve, allow_delete):
    expected, merged = load_stage(inbox)
    actual = {path: sha(project_sync.selected(path)) for path in expected}
    conflicts = sorted(p for p in expected if expected[p] != actual[p])
    after = {p: sha(data) for p, data in merged.items()}
    changes = sorted(p for p in merged if expected[p] != after[p])
    deleted = [p for p in changes if merged[p] is None]
    report = dict(project=Path.cwd().name, changes=changes, deleted=deleted, conflicts=conflicts,
                  previous=expected, merged=after)
    if not conflicts:
        report["approval"] = sha(harness.encoded(report))
    if approve is not None:
        harness.require(not conflicts and approve == report["approval"], "Sync review expired.")
        harness.require(not deleted or allow_delete, "Deletion requires --allow-delete.")
        for path in changes:
            replace_existing(path, expected[path], merged[path])
        harness.require(all(sha(project_sync.selected(p)) == after[p] for p in merged),
                        "Project changed during sync. Review both copies.")
        report["applied"] = len(changes)
    return report


def main(argv=None, incoming=Path("/run/incoming")):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("harness", "sync", "backup"))
    parser.add_argument("--approve")
    parser.add_argument("--harness", action="store_true")
    parser.add_argument("--allow-delete", action="store_true")
    args = parser.parse_args(argv)
    try:
        if args.command == "backup":
            return backup(args.approve, args.harness)
        inbox = harness.root(incoming)
        harness.separate(inbox, Path.cwd())
        if args.command == "harness":
            result = import_harness(inbox, args.approve)
        else:
            result = synchronize(inbox, args.approve, args.allow_delete)
        print(json.dumps(result, sort_keys=True))
    except harness.Refused as error:
        sys.exit(str(error))
    except (OSError, ValueError, RuntimeError, TypeError, KeyError):
        sys.exit("Transfer refused. Check the project, inbox, paths and hashes.")


if __name__ == "__main__":
    main()
