"""Overlay audited renderer classes from the compiled fork on the official JAR."""

import argparse
from copy import copy
import hashlib
import json
from pathlib import Path
import subprocess
from zipfile import ZipFile


OFFICIAL_SHA256 = "7524ec104cc062ba7f599e9de53f0f609af24e7780f1e7569c671c47ef09b976"
RENDER_PACKAGE = "fi.dy.masa.litematica.render."


def signatures(jar, class_path):
    class_name = class_path.removesuffix(".class").replace("/", ".")
    output = subprocess.check_output(
        ["javap", "-private", "-s", "-classpath", str(jar), class_name],
        text=True,
    ).splitlines()
    header = next(line.strip() for line in output if line.rstrip().endswith("{"))
    members = {
        (output[index - 1].strip(), line.strip().removeprefix("descriptor: "))
        for index, line in enumerate(output)
        if line.strip().startswith("descriptor: ")
    }
    return header, members


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--official", required=True, type=Path)
    cli.add_argument("--compiled", required=True, type=Path)
    cli.add_argument("--output", required=True, type=Path)
    cli.add_argument("--class", required=True, action="append", dest="classes")
    cli.add_argument("--locale", type=Path)
    args = cli.parse_args()

    if sha256(args.official) != OFFICIAL_SHA256:
        raise ValueError("Baseline SHA-256 mismatch")
    if any(not name.startswith(RENDER_PACKAGE) or "/" in name for name in args.classes):
        raise ValueError("Only renderer classes can be overlaid")

    with ZipFile(args.official) as official, ZipFile(args.compiled) as compiled:
        edits = {}
        for class_name in args.classes:
            path = class_name.replace(".", "/")
            if path + ".class" not in compiled.namelist():
                raise ValueError(f"Compiled class missing: {class_name}")
            selected = [
                name for name in compiled.namelist()
                if name == path + ".class" or (name.startswith(path + "$") and name.endswith(".class"))
            ]
            for name in selected:
                changed = compiled.read(name)
                if name in official.namelist():
                    if changed == official.read(name):
                        continue
                    original_header, original_members = signatures(args.official, name)
                    changed_header, changed_members = signatures(args.compiled, name)
                    if original_header != changed_header or not original_members <= changed_members:
                        raise ValueError(f"Class ABI changed: {name}. Missing {original_members - changed_members}")
                edits[name] = changed
        if not edits:
            raise ValueError("No renderer bytecode changed")
        if args.locale:
            name = "assets/litematica/lang/vi_vn.json"
            if name in official.namelist():
                raise ValueError("Baseline already contains vi_vn")
            edits[name] = args.locale.read_bytes()

        args.output.parent.mkdir(parents=True, exist_ok=True)
        with ZipFile(args.output, "x") as output:
            for entry in official.infolist():
                if entry.filename in edits:
                    output.writestr(copy(entry), edits[entry.filename])
                else:
                    output.writestr(copy(entry), official.read(entry))
            for name in sorted(edits.keys() - set(official.namelist())):
                output.writestr(name, edits[name])

        with ZipFile(args.output) as output:
            if output.testzip() is not None:
                raise ValueError("Output archive failed CRC verification")
            if set(output.namelist()) != set(official.namelist()) | edits.keys():
                raise ValueError("Unexpected archive entry set")
            for name in official.namelist():
                if name not in edits and output.read(name) != official.read(name):
                    raise ValueError(f"Unexpected archive entry change: {name}")
    print(json.dumps({
        "baseline_sha256": OFFICIAL_SHA256,
        "candidate_sha256": sha256(args.output),
        "changed_entries": sorted(edits),
    }, indent=2))


if __name__ == "__main__":
    main()
