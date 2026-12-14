#!/usr/bin/env bash
set -euo pipefail

if (($# == 0)); then
	printf 'Usage: %s COMMAND [ARG... ]\n' "$0" >&2
	exit 2
fi

for attempt in 1 2 3; do
	log_file="$(mktemp)"
	set +e
	"$@" 2>&1 | tee "$log_file"
	command_status=${PIPESTATUS[0]}
	set -e

	if ((command_status == 0)); then
		rm -f "$log_file"
		exit 0
	fi

	if ! grep -Eqi '(HTTP|status code|Received).{0,30}429|429.{0,30}Too Many Requests' "$log_file"; then
		exit "$command_status"
	fi

	if ((attempt == 3)); then
		exit "$command_status"
	fi

	sleep "$((attempt * 15))"
done
