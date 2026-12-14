#!/usr/bin/env python3
"""Validate a new locale against the official Litematica 0.26.17 resources."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile


OFFICIAL_SHA256 = "7524ec104cc062ba7f599e9de53f0f609af24e7780f1e7569c671c47ef09b976"
LANG_PATH = "assets/litematica/lang/"
FORMAT = re.compile(
    r"%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?"
    r"(?:[tT][A-Za-z]|[bBhHsScCdoxXeEfgGaAn%])"
)
COLOR = re.compile(r"§[0-9a-fk-or]", re.IGNORECASE)


def unique_object(entries):
    result = {}
    for key, value in entries:
        if key in result:
            raise ValueError(f"duplicate locale key: {key}")
        if not isinstance(value, str) or not value:
            raise ValueError(f"locale value must be a non-empty string: {key}")
        result[key] = value
    return result


def parse_locale(data, label):
    try:
        locale = json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
    except (UnicodeDecodeError, json.JSONDecodeError, ValueError) as error:
        raise ValueError(f"{label}: {error}") from error
    if not isinstance(locale, dict):
        raise ValueError(f"{label}: top-level JSON value must be an object")
    return locale


def validate(english, vietnamese):
    errors = []
    missing = sorted(english.keys() - vietnamese.keys())
    extra = sorted(vietnamese.keys() - english.keys())
    if missing:
        errors.append(f"missing keys: {missing[:12]}")
    if extra:
        errors.append(f"unknown keys: {extra[:12]}")

    for key in english.keys() & vietnamese.keys():
        source = english[key]
        translated = vietnamese[key]
        if FORMAT.findall(source) != FORMAT.findall(translated):
            errors.append(f"{key}: printf placeholders or order differ")
        if COLOR.findall(source) != COLOR.findall(translated):
            errors.append(f"{key}: Minecraft formatting codes differ")
        if source.count("\n") != translated.count("\n"):
            errors.append(f"{key}: newline count differs")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--english", type=Path, required=True)
    parser.add_argument("--vietnamese", type=Path, required=True)
    args = parser.parse_args()

    digest = hashlib.sha256(args.baseline.read_bytes()).hexdigest()
    if digest != OFFICIAL_SHA256:
        raise ValueError(f"official baseline SHA-256 mismatch: {digest}")

    with zipfile.ZipFile(args.baseline) as jar:
        english_jar = parse_locale(jar.read(LANG_PATH + "en_us.json"), "official en_us.json")
    english_source = parse_locale(args.english.read_bytes(), str(args.english))
    vietnamese = parse_locale(args.vietnamese.read_bytes(), str(args.vietnamese))
    if english_jar != english_source:
        raise ValueError("source en_us.json differs from the official release resource")

    errors = validate(english_jar, vietnamese)
    if errors:
        raise ValueError("\n".join(errors))
    print(
        f"Locale validation passed: {len(english_jar)} keys, "
        "ordered printf placeholders, formatting codes, and newlines."
    )


if __name__ == "__main__":
    main()
