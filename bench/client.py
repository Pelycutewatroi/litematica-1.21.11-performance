"""Prepare and run a pinned production Fabric client on a GitHub Linux runner."""

import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import time
import urllib.request


LITEMATICA = (
    "https://cdn.modrinth.com/data/bEpr0Arc/versions/GonKJCVX/litematica-fabric-1.21.11-0.26.17.jar",
    "7524ec104cc062ba7f599e9de53f0f609af24e7780f1e7569c671c47ef09b976",
)
MALILIB = (
    "https://cdn.modrinth.com/data/GcWjdA9I/versions/LqY0Qpks/malilib-fabric-1.21.11-0.27.21.jar",
    "cda51a9be9faf61fbdc44a81d4cc3f6c2abc9f096a3c41d7b49ca3cdd008e3e3",
)
FABRIC_API = (
    "https://cdn.modrinth.com/data/P7dR8mSH/versions/i5tSkVBH/fabric-api-0.141.3%2B1.21.11.jar",
    "50de67eb221f0b38216da8668b09ca311327040e",
)
MC = "1.21.11"
LOADER = "0.19.5"
WIDTH = 960
HEIGHT = 540


def digest(path, algorithm="sha256"):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def download(url, target, checksum=None):
    algorithm = {40: "sha1", 64: "sha256"}.get(len(checksum or ""))
    if target.is_file() and (checksum is None or digest(target, algorithm) == checksum):
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    staging = target.with_suffix(target.suffix + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "Litematica-1.21.11-benchmark/1"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=45) as response, staging.open("wb") as out:
                shutil.copyfileobj(response, out)
            if checksum is not None and digest(staging, algorithm) != checksum:
                raise ValueError(f"Checksum mismatch for {url}")
            staging.replace(target)
            return target
        except (OSError, ValueError) as error:
            staging.unlink(missing_ok=True)
            if attempt == 2:
                raise error
            time.sleep(2 ** attempt)


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def allowed(library):
    rules = library.get("rules")
    if not rules:
        return True
    enabled = False
    for rule in rules:
        system = rule.get("os", {})
        if rule.get("features") or system.get("name") not in (None, "linux"):
            continue
        if system.get("arch") not in (None, "x86_64", "amd64"):
            continue
        enabled = rule["action"] == "allow"
    return enabled


def library_request(library, root):
    if "downloads" in library:
        artifact = library["downloads"]["artifact"]
        return artifact["url"], root / artifact["path"], artifact["sha1"]
    group, name, version = library["name"].split(":")
    path = f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}.jar"
    return library["url"] + path, root / path, None


def prepare(cache):
    if platform.machine() != "x86_64":
        raise RuntimeError("The production launcher currently pins Linux x86-64 natives.")
    manifest = read_json(download(
        "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
        cache / "minecraft-versions.json",
    ))
    entry = next(entry for entry in manifest["versions"] if entry["id"] == MC)
    game = read_json(download(entry["url"], cache / "minecraft.json", entry["sha1"]))
    fabric = read_json(download(
        f"https://meta.fabricmc.net/v2/versions/loader/{MC}/{LOADER}/profile/json",
        cache / "fabric.json",
    ))
    assets = game["assetIndex"]
    index = read_json(download(
        assets["url"], cache / f"assets/indexes/{assets['id']}.json", assets["sha1"],
    ))
    selected = [lib for lib in game["libraries"] if allowed(lib)]
    libs = [library_request(lib, cache / "libraries") for lib in selected + fabric["libraries"]]
    client = game["downloads"]["client"]
    libs.append((client["url"], cache / "minecraft.jar", client["sha1"]))
    requests = libs + [
        (url, cache / "mods" / name, checksum)
        for name, (url, checksum) in {
            "litematica.jar": LITEMATICA, "malilib.jar": MALILIB, "fabric-api.jar": FABRIC_API,
        }.items()
    ]
    # Vanilla textures and fonts are on the client classpath. Fetch external locale assets
    # for en_us/vi_vn and leave external audio off in the controlled benchmark.
    assets_to_fetch = {
        item["hash"] for name, item in index["objects"].items()
        if name.endswith(("/en_us.json", "/vi_vn.json"))
    }
    requests.extend(
        (f"https://resources.download.minecraft.net/{value[:2]}/{value}",
         cache / "assets/objects" / value[:2] / value, value)
        for value in sorted(assets_to_fetch)
    )
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        list(pool.map(lambda args: download(*args), requests))
    (cache / "launch.json").write_text(json.dumps({
        "class_path": [str(path) for _, path, _ in libs],
        "main_class": fabric["mainClass"],
        "asset_index": assets["id"],
        "fabric": LOADER,
        "minecraft": MC,
    }, indent=2) + "\n", encoding="utf-8")


def run_client(args):
    cache, run = args.cache.resolve(), args.out.resolve()
    profile = read_json(cache / "launch.json")
    game = run / "game"
    mods = game / "mods"
    mods.mkdir(parents=True, exist_ok=False)
    outputs = run / "measurements"
    outputs.mkdir()
    tested_jar = (args.jar or cache / "mods/litematica.jar").resolve(strict=True)
    fixed_mods = [cache / "mods/malilib.jar", cache / "mods/fabric-api.jar"]
    extra_mods = [path.resolve(strict=True) for path in args.mod]
    for mod in [tested_jar, *fixed_mods, *extra_mods]:
        shutil.copy2(mod, mods / mod.name)
    if args.world:
        shutil.copytree(args.world, game / "saves/Benchmark")
    (game / "options.txt").write_text(
        "version:4671\nrenderDistance:12\nsimulationDistance:5\nmaxFps:260\n"
        "enableVsync:false\npauseOnLostFocus:false\ngraphicsMode:fast\n"
        f"lang:{args.locale}\nsoundCategory_master:0.0\nautoJump:false\n"
        "biomeBlendRadius:0\ncloudStatus:off\nentityDistanceScaling:1.0\n",
        encoding="utf-8",
    )
    cores = sorted(os.sched_getaffinity(0))[:2]
    if len(cores) != 2:
        raise RuntimeError(f"Two allowed logical CPUs are required, found {cores}")
    metadata = {
        "minecraft": MC, "fabric_loader": LOADER, "command_cpus": cores,
        "heap_initial_mib": 512, "heap_max_mib": 2048, "width": WIDTH, "height": HEIGHT,
        "locale": args.locale, "scenario": args.scenario,
        "mods": {mod.name: digest(mod) for mod in sorted(mods.iterdir())},
        "run_id": os.environ.get("GITHUB_RUN_ID"), "commit": os.environ.get("GITHUB_SHA"),
    }
    (run / "metadata.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    java = [
        "taskset", "-c", ",".join(map(str, cores)),
        "java", "-Xms512m", "-Xmx2048m", "-XX:ActiveProcessorCount=2",
        "-XX:NativeMemoryTracking=summary", "-XX:+StartAttachListener",
        f"-XX:StartFlightRecording=filename={outputs / 'client.jfr'},settings=profile,dumponexit=true,maxsize=96m",
        "-Djava.awt.headless=true",
        f"-Dlitematica.bench.output={outputs / 'frames.csv'}",
        f"-Dlitematica.bench.scenario={args.scenario}",
    ]
    if args.schematic:
        java.append(f"-Dlitematica.bench.schematic={args.schematic.resolve(strict=True)}")
    java.extend([
        "-cp", os.pathsep.join(profile["class_path"]), profile["main_class"],
        "--username", "LitematicaBench", "--version", MC, "--versionType", "release",
        "--gameDir", str(game), "--assetsDir", str(cache / "assets"),
        "--assetIndex", profile["asset_index"], "--uuid", "f57d63ec1ca7429d9ac093a5f2b9599f",
        "--accessToken", "0", "--width", str(WIDTH), "--height", str(HEIGHT),
    ])
    if args.world:
        java.extend(["--quickPlaySingleplayer", "Benchmark"])
    with (run / "client.log").open("wb") as log, (outputs / "process-memory.csv").open("w") as memory:
        memory.write("elapsed_s,rss_kib,pss_kib\n")
        with subprocess.Popen(java, cwd=game, stdout=log, stderr=subprocess.STDOUT) as process:
            started = time.monotonic()
            while process.poll() is None:
                elapsed = time.monotonic() - started
                if elapsed > args.timeout:
                    process.terminate()
                    try:
                        process.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        process.kill()
                    raise RuntimeError(f"Client did not complete within {args.timeout}s")
                try:
                    fields = dict(
                        line.split(":", maxsplit=1)
                        for line in Path(f"/proc/{process.pid}/smaps_rollup").read_text().splitlines()
                        if ":" in line
                    )
                    memory.write(f"{elapsed:.3f},{fields['Rss'].split()[0]},{fields['Pss'].split()[0]}\n")
                    memory.flush()
                except (OSError, KeyError):
                    pass
                time.sleep(0.5)
            if process.returncode:
                raise RuntimeError(f"Client exited with {process.returncode}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("prepare")
    run = commands.add_parser("run")
    run.add_argument("--out", type=Path, required=True)
    run.add_argument("--jar", type=Path)
    run.add_argument("--mod", type=Path, action="append", default=[])
    run.add_argument("--world", type=Path)
    run.add_argument("--schematic", type=Path)
    run.add_argument("--scenario", default="smoke")
    run.add_argument("--locale", default="en_us", choices=["en_us", "vi_vn"])
    run.add_argument("--timeout", type=int, default=360)
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.cache.resolve())
    else:
        run_client(args)


if __name__ == "__main__":
    main()
