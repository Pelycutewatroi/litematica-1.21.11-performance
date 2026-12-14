"""Verify a new Litematica locale and package it on the official binary."""

import argparse
from copy import copy
import hashlib
import json
from pathlib import Path
import re
import zipfile


LANG_PATH = "assets/litematica/lang/"
BASELINE_SHA256 = "7524ec104cc062ba7f599e9de53f0f609af24e7780f1e7569c671c47ef09b976"
FORMAT = re.compile(r"%(?:\d+\$)?[-#+0,(<]*\d*(?:\.\d+)?(?:[tT][A-Za-z]|[bBhHsScCdoxXeEfgGaAn%])")
COLOR = re.compile(r"§[0-9a-fk-or]", flags=re.IGNORECASE)


def unique_object(entries):
    result = {}
    for key, value in entries:
        if key in result:
            raise ValueError(f"Trùng khóa ngôn ngữ: {key}")
        if not isinstance(value, str) or not value:
            raise ValueError(f"Chuỗi ngôn ngữ trống hoặc sai kiểu: {key}")
        result[key] = value
    return result


def read_locale(data):
    return json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--english", type=Path, required=True)
    parser.add_argument("--vietnamese", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    if hashlib.sha256(args.baseline.read_bytes()).hexdigest() != BASELINE_SHA256:
        raise ValueError("JAR chính thức sai SHA-256")
    with zipfile.ZipFile(args.baseline) as baseline:
        english = read_locale(baseline.read(LANG_PATH + "en_us.json"))
        translation = read_locale(args.vietnamese.read_bytes())
        if english != read_locale(args.english.read_bytes()):
            raise ValueError("en_us của source khác en_us trong JAR chính thức")
        if set(english) != set(translation):
            raise ValueError(
                f"Thiếu khóa {sorted(set(english) - set(translation))}. "
                f"Thừa khóa {sorted(set(translation) - set(english))}."
            )
        mismatches = []
        for key, original in english.items():
            translated = translation[key]
            if FORMAT.findall(original) != FORMAT.findall(translated):
                mismatches.append(f"{key}: format {FORMAT.findall(original)} -> {FORMAT.findall(translated)}")
            if COLOR.findall(original) != COLOR.findall(translated):
                mismatches.append(f"{key}: mã màu")
            if original.count("\n") != translated.count("\n"):
                mismatches.append(f"{key}: số dòng")
        if mismatches:
            raise ValueError("\n".join(mismatches))
        locale_name = LANG_PATH + "vi_vn.json"
        if locale_name in baseline.namelist():
            raise ValueError("JAR chính thức đã có vi_vn")
        args.out.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.out, mode="x") as output:
            for entry in baseline.infolist():
                output.writestr(copy(entry), baseline.read(entry))
            locale_entry = zipfile.ZipInfo(locale_name)
            locale_entry.compress_type = zipfile.ZIP_DEFLATED
            output.writestr(locale_entry, args.vietnamese.read_bytes())

        with zipfile.ZipFile(args.out) as output:
            if output.testzip() is not None:
                raise ValueError("Kiểm tra CRC của JAR thất bại")
            if set(output.namelist()) != {*baseline.namelist(), locale_name}:
                raise ValueError("Tập tài nguyên JAR thay đổi ngoài locale mới")
            for entry in baseline.namelist():
                if baseline.read(entry) != output.read(entry):
                    raise ValueError(f"Tài nguyên chính thức bị thay đổi: {entry}")
    print(f"Đã xác minh {len(english)} khóa, placeholder, mã màu và số dòng.")
    print(f"{hashlib.sha256(args.out.read_bytes()).hexdigest()}  {args.out.name}")


if __name__ == "__main__":
    main()
