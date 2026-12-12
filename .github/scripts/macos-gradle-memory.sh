#!/usr/bin/env bash
#
# Usage: macos-gradle-memory.sh setup | report
#
# setup: sizes Gradle for the runner and starts a background memory sampler.
# report: prints the sampler log and the peak swap use.
#
# The repo's gradle.properties asks for two 10g heaps, more than a hosted macOS
# runner has. ~/.gradle/gradle.properties takes precedence over the project's,
# and also reaches the gradlew that Xcode's build phase starts.
set -euo pipefail

LOG="${RUNNER_TEMP:-/tmp}/memory-samples.log"

sample() {
  set +e
  while true; do
    local swap free swapouts top
    swap=$(sysctl -n vm.swapusage | sed -E 's/.*used = ([0-9.]+M).*/\1/')
    free=$(memory_pressure -Q | sed -E 's/.*: ([0-9]+%).*/\1/')
    swapouts=$(vm_stat | awk '/Swapouts/ { gsub(/\./, "", $2); print $2 }')
    top=$(ps -Ao rss=,comm= -m | head -1 | awk '{ printf "%dM %s", $1 / 1024, $2 }')
    echo "$(date +%T) swap_used=$swap free=$free swapouts=$swapouts top=$top"
    sleep 30
  done
}

case "${1:-}" in
  setup)
    mem_gb=$(( $(sysctl -n hw.memsize) / 1024 / 1024 / 1024 ))
    echo "Runner: $(sysctl -n hw.ncpu) CPUs, ${mem_gb} GB RAM"
    mkdir -p "$HOME/.gradle"
    cat >> "$HOME/.gradle/gradle.properties" <<'EOF'
org.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g
kotlin.compiler.execution.strategy=in-process
EOF
    cat "$HOME/.gradle/gradle.properties"
    nohup bash "$0" sample > "$LOG" 2>&1 &
    ;;
  sample)
    sample
    ;;
  report)
    cat "$LOG" || true
    echo "Peak swap used: $(sed -nE 's/.*swap_used=([0-9.]+)M.*/\1/p' "$LOG" | sort -n | tail -1)M"
    ;;
  *)
    echo "usage: $0 setup|report" >&2
    exit 2
    ;;
esac
