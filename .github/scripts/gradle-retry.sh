#!/usr/bin/env bash
set -euo pipefail

if [[ $# -eq 0 ]]; then
  echo "Usage: gradle-retry.sh <gradle arguments...>" >&2
  exit 2
fi

log_file="$(mktemp)"
trap 'rm -f "$log_file"' EXIT

for attempt in 1 2 3 4 5; do
  : > "$log_file"
  set +e
  gradle "$@" 2>&1 | tee "$log_file"
  status=${PIPESTATUS[0]}
  set -e

  if [[ $status -eq 0 ]]; then
    exit 0
  fi

  # Retry only failures that plausibly come from transient repository/network access.
  # Compilation, test, assertion and configuration failures remain immediate failures.
  if [[ $attempt -eq 5 ]] || ! grep -Eiq \
    'plugin .* was not found|could not resolve plugin artifact|could not resolve .*|unknownhostexception|connection reset|connection timed out|read timed out|HTTP[^[:cntrl:]]*(429|500|502|503|504)' \
    "$log_file"; then
    exit "$status"
  fi

  delay=$((attempt * 15))
  echo "::warning::Gradle dependency/repository resolution failed on attempt $attempt/5; retrying after ${delay}s."
  sleep "$delay"
done

exit 1
