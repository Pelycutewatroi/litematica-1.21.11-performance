#!/usr/bin/env bash
set -euo pipefail

cache=$1
out=$2
repeats=$3
mode=$4
candidate=${5:-}
mkdir -p "$out"
out=$(realpath "$out")

harness=$(find bench/build/libs -maxdepth 1 -name 'litematica-benchmark-*.jar' ! -name '*-sources.jar' ! -name '*-dev.jar' -print)
if [[ ! -f "$harness" ]]; then
  printf 'Không tìm thấy đúng một JAR đo: %s\n' "$harness" >&2
  exit 1
fi
if ! command -v taskset >/dev/null 2>&1; then
  printf 'Không tìm thấy taskset để cố định CPU affinity cho client.\n' >&2
  exit 1
fi
cpu_set=$(python3 -c 'import os; print(",".join(map(str, sorted(os.sched_getaffinity(0))[:2])))')
if [[ -z "$cpu_set" ]]; then
  printf 'Không xác định được CPU affinity cho client.\n' >&2
  exit 1
fi
printf 'Client CPU affinity: %s\n' "$cpu_set"

python3 bench/make_world.py "$out/Benchmark"
python3 bench/make_workloads.py "$out/workloads"
scenarios=(empty flat-10k)
if [[ "$mode" == 'mismatch-overlay' ]]; then
  scenarios=(mismatch-overlay)
elif [[ "$mode" == 'sections' ]]; then
  scenarios=(section-gaps-80k)
elif [[ "$mode" == 'targeted' ]]; then
  scenarios+=(mixed-100k)
fi
if [[ "$mode" == 'full' ]]; then
  scenarios+=(mixed-100k dense-500k sparse-1m)
fi

for trial in $(seq 1 "$repeats"); do
  for scenario in "${scenarios[@]}"; do
    variants=(official)
    if [[ -n "$candidate" ]]; then
      variants+=(candidate)
      if (( trial % 2 == 0 )); then variants=(candidate official); fi
    fi
    for variant in "${variants[@]}"; do
      dir="$out/$variant-$scenario-$trial"
      args=(--out "$dir" --world "$out/Benchmark" --mod "$harness" --scenario "$scenario")
      if [[ "$variant" == 'candidate' ]]; then args+=(--jar "$candidate"); fi
      if [[ "$scenario" == 'mismatch-overlay' ]]; then
        args+=(--scenario mismatch-overlay --schematic "$out/workloads/section-gaps-80k.litematic")
      elif [[ "$scenario" != 'empty' ]]; then
        args+=(--schematic "$out/workloads/$scenario.litematic")
      fi
      if ! taskset -c "$cpu_set" xvfb-run -a -s '-screen 0 1280x720x24' env LIBGL_ALWAYS_SOFTWARE=1 \
        python3 bench/client.py --cache "$cache" run "${args[@]}"; then
        tail -100 "$dir/client.log"
        exit 1
      fi
      grep -F '[LitematicaBench]' "$dir/client.log"
      jfr summary "$dir/measurements/client.jfr" > "$dir/measurements/jfr-summary.txt"
      # Keep the raw JFR for profiling, but export only compact GC events. Dumping
      # every allocation sample to JSON expands a 5 MiB recording past 300 MiB
      # and can consume the entire Actions job timeout during post-processing.
      jfr print --json --events jdk.GCHeapSummary,jdk.GarbageCollection \
        "$dir/measurements/client.jfr" > "$dir/measurements/jfr-events.json"
      if [[ -d "$dir/game/screenshots" ]]; then mv "$dir/game/screenshots" "$dir/measurements/"; fi
      if [[ -d "$dir/game/crash-reports" ]]; then mv "$dir/game/crash-reports" "$dir/measurements/"; fi
      rm -r -- "$dir/game"
    done
  done
done
python3 bench/summarize.py "$out"
if [[ "$mode" == 'mismatch-overlay' ]]; then
  python3 bench/assert_mismatch_overlay.py "$out"
fi
