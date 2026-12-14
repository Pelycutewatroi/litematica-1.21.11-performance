#!/usr/bin/env python3
"""Assert client-only extra-block overlay remains visible in official and candidate screenshots."""
import hashlib
import json
import sys
from pathlib import Path

from PIL import Image


def fail(message: str) -> None:
    raise SystemExit(f"MISMATCH_OVERLAY_ASSERT_FAIL: {message}")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_trial(root: Path, variant: str) -> Path:
    trial = root / f"{variant}-mismatch-overlay-1"
    log = (trial / "client.log").read_text(encoding="utf-8", errors="replace")
    required = (
        "CLIENT_ONLY_BLOCK_VERIFIED",
        "stone_present=true",
        "SCHEMATIC_LOADED scenario=mismatch-overlay blocks=81920",
        "SETTLED scenario=mismatch-overlay",
        "SCREENSHOT_REQUESTED scenario=mismatch-overlay",
        "RUN_COMPLETE scenario=mismatch-overlay settled=true",
    )
    for marker in required:
        if marker not in log:
            fail(f"{variant} missing marker {marker!r}")
    shots = sorted((trial / "measurements" / "screenshots").glob("litematica-bench-mismatch-overlay-pose-*.png"))
    if not shots:
        fail(f"{variant} has no mismatch overlay screenshot")
    return shots[0]


def magenta_count(path: Path) -> int:
    image = Image.open(path).convert("RGB")
    width, height = image.size
    # Camera is deliberately aimed at the client-only block, placing its overlay
    # near the image center. Restrict detection to the central 40% to avoid HUD.
    crop = image.crop((int(width * .3), int(height * .3), int(width * .7), int(height * .7)))
    count = 0
    for red, green, blue in crop.getdata():
        if red > 45 and blue > 45 and red > green * 1.25 and blue > green * 1.2:
            count += 1
    return count


def main() -> None:
    root = Path(sys.argv[1])
    official = load_trial(root, "official")
    candidate = load_trial(root, "candidate")
    official_count = magenta_count(official)
    candidate_count = magenta_count(candidate)
    if official_count < 8:
        fail(f"official screenshot has only {official_count} magenta overlay pixels in central ROI")
    if candidate_count < 8:
        fail(f"candidate screenshot has only {candidate_count} magenta overlay pixels in central ROI")
    if official_count != candidate_count:
        fail(f"overlay ROI pixel counts differ: official={official_count}, candidate={candidate_count}")
    if sha256(official) != sha256(candidate):
        fail("official and candidate screenshots differ for deterministic probe camera")
    report = {
        "result": "PASS",
        "official_screenshot": official.name,
        "candidate_screenshot": candidate.name,
        "official_overlay_pixels_in_central_roi": official_count,
        "candidate_overlay_pixels_in_central_roi": candidate_count,
        "screenshot_sha256": sha256(candidate),
    }
    (root / "mismatch-overlay-assertion.json").write_text(json.dumps(report, indent=2) + "\n")
    print("MISMATCH_OVERLAY_ASSERT_PASS " + json.dumps(report, sort_keys=True))


if __name__ == "__main__":
    main()
