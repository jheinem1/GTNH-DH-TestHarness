#!/usr/bin/env bash
set -euo pipefail

INSTANCE_DIR="${INSTANCE_DIR:-/var/home/jhein/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/instances/GT_New_Horizons_2.8.3_DH_Test}"
MC_DIR="$INSTANCE_DIR/.minecraft"
PROJECT_DIR="${PROJECT_DIR:-/var/home/jhein/Projects/GTNH-DH-TestHarness}"
DH_REPO_DIR="${DH_REPO_DIR:-/var/home/jhein/Projects/DistantHorizonsStandalone}"
RUN_ROOT="${RUN_ROOT:-$DH_REPO_DIR/dh-test-runs/$(date +%Y%m%d-%H%M%S)}"
RUN_ID="$(basename "$RUN_ROOT")"
HARNESS_STAGE_ROOT="$MC_DIR/gtnh-dh-harness-runs/$RUN_ID"
PRISM="${PRISM:-flatpak run --env=QT_QPA_PLATFORM=xcb --env=SDL_VIDEODRIVER=x11 org.prismlauncher.PrismLauncher}"
INSTANCE_NAME="${INSTANCE_NAME:-GT_New_Horizons_2.8.3_DH_Test}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-900}"

INSTALLED_JAR="$MC_DIR/mods/gtnh-dh-test-harness-1.0.0.jar"
BACKUP_DIR="$RUN_ROOT/_config-backup"

mkdir -p "$RUN_ROOT" "$BACKUP_DIR"

HARNESS_JAR="$(
  find "$PROJECT_DIR/build/libs" -maxdepth 1 -type f \
    -name 'gtnh-dh-test-harness*.jar' \
    ! -name '*-dev.jar' \
    ! -name '*-sources.jar' \
    -printf '%T@ %p\n' | sort -nr | awk 'NR == 1 { $1 = ""; sub(/^ /, ""); print }'
)"

if [[ -z "$HARNESS_JAR" || ! -f "$HARNESS_JAR" ]]; then
  echo "Harness jar missing under: $PROJECT_DIR/build/libs" >&2
  echo "Run ./gradlew build first." >&2
  exit 1
fi

echo "Installing harness jar: $HARNESS_JAR"
cp -f "$HARNESS_JAR" "$INSTALLED_JAR"

CONFIG_FILES=(
  "$INSTANCE_DIR/instance.cfg"
  "$MC_DIR/options.txt"
  "$MC_DIR/config/DistantHorizons.toml"
  "$MC_DIR/config/shaders.properties"
  "$MC_DIR/config/angelica.cfg"
  "$MC_DIR/config/angelica-compat.cfg"
  "$MC_DIR/config/angelica-modules.cfg"
  "$MC_DIR/config/angelica-options.json"
)

backup_configs() {
  for path in "${CONFIG_FILES[@]}"; do
    if [[ -f "$path" ]]; then
      local rel="${path#$INSTANCE_DIR/}"
      mkdir -p "$BACKUP_DIR/$(dirname "$rel")"
      cp -f "$path" "$BACKUP_DIR/$rel"
    fi
  done
}

restore_configs() {
  for path in "${CONFIG_FILES[@]}"; do
    local rel="${path#$INSTANCE_DIR/}"
    if [[ -f "$BACKUP_DIR/$rel" ]]; then
      cp -f "$BACKUP_DIR/$rel" "$path"
    fi
  done
}

set_prop() {
  local file="$1"
  local key="$2"
  local value="$3"
  if grep -q "^$key" "$file"; then
    KEY="$key" VALUE="$value" perl -0pi -e 's{^\Q$ENV{KEY}\E.*}{$ENV{KEY} . $ENV{VALUE}}me' "$file"
  else
    printf '%s%s\n' "$key" "$value" >> "$file"
  fi
}

set_toml_string() {
  local key="$1"
  local value="$2"
  perl -0pi -e "s/(^\\s*\\Q$key\\E\\s*=\\s*)\"[^\"]*\"/\${1}\"$value\"/m" "$MC_DIR/config/DistantHorizons.toml"
}

set_toml_bool() {
  local key="$1"
  local value="$2"
  perl -0pi -e "s/(^\\s*\\Q$key\\E\\s*=\\s*)(true|false)/\${1}$value/m" "$MC_DIR/config/DistantHorizons.toml"
}

apply_common_case_config() {
  local case_id="$1"
  local out_dir="$2"
  set_prop "$MC_DIR/options.txt" "renderDistance:" "6"
  set_prop "$INSTANCE_DIR/instance.cfg" "JvmArgs=" "-XX:+UseCompactObjectHeaders -DgtnhDhHarness.autorun=true -DgtnhDhHarness.caseId=$case_id -DgtnhDhHarness.outputDir=$out_dir"
  set_toml_bool "enableServerGeneration" "false"
  set_toml_bool "enableDistantGeneration" "true"
  set_toml_string "rendererMode" "DEFAULT"
  set_toml_string "overdrawPrevention" "-1.0"
  set_toml_bool "enableCaveCulling" "true"
  set_prop "$MC_DIR/config/shaders.properties" "enableShaders=" "false"
}

apply_case() {
  local case_id="$1"
  local out_dir="$2"
  apply_common_case_config "$case_id" "$out_dir"

  case "$case_id" in
    baseline_no_shaders)
      ;;
    dh_disabled_control)
      set_toml_string "rendererMode" "DISABLED"
      ;;
    low_overdraw)
      set_toml_string "overdrawPrevention" "0.2"
      ;;
    cave_culling_off)
      set_toml_bool "enableCaveCulling" "false"
      ;;
    shaders_on)
      set_prop "$MC_DIR/config/shaders.properties" "enableShaders=" "true"
      ;;
    shader_control_dh_disabled)
      set_prop "$MC_DIR/config/shaders.properties" "enableShaders=" "true"
      set_toml_string "rendererMode" "DISABLED"
      ;;
    *)
      echo "Unknown case: $case_id" >&2
      exit 1
      ;;
  esac
}

collect_case_artifacts() {
  local out_dir="$1"
  local stage_dir="${2:-}"
  mkdir -p "$out_dir/config" "$out_dir/logs"
  if [[ -n "$stage_dir" && -d "$stage_dir" ]]; then
    cp -a "$stage_dir"/. "$out_dir"/
  fi
  cp -f "$MC_DIR/logs/latest.log" "$out_dir/logs/latest.log" 2>/dev/null || true
  cp -f "$MC_DIR/logs/fml-client-latest.log" "$out_dir/logs/fml-client-latest.log" 2>/dev/null || true
  cp -f "$MC_DIR/config/DistantHorizons.toml" "$out_dir/config/DistantHorizons.toml" 2>/dev/null || true
  cp -f "$MC_DIR/config/shaders.properties" "$out_dir/config/shaders.properties" 2>/dev/null || true
  cp -f "$MC_DIR/options.txt" "$out_dir/config/options.txt" 2>/dev/null || true
  find "$MC_DIR/crash-reports" -maxdepth 1 -type f -newer "$out_dir/.case-start" -exec cp -f {} "$out_dir/" \; 2>/dev/null || true
}

scan_case_logs() {
  local out_dir="$1"
  local log="$out_dir/logs/fml-client-latest.log"
  local latest="$out_dir/logs/latest.log"
  if [[ ! -f "$out_dir/COMPLETE" ]]; then
    echo "FAIL: harness did not write COMPLETE" > "$out_dir/validation.txt"
    return 1
  fi
  if find "$out_dir" -maxdepth 1 -name 'crash-*.txt' | grep -q .; then
    echo "FAIL: new crash report copied" > "$out_dir/validation.txt"
    return 1
  fi
  if ! grep -q 'LoadComplete - Distant Horizons' "$log"; then
    echo "FAIL: Distant Horizons LoadComplete not found" > "$out_dir/validation.txt"
    return 1
  fi
  if grep -Eiq 'Distant Horizons requires a newer version|Distant Horizons.*Missing dependency|Angelica.*Missing dependency|lwjgl3ify.*Missing dependency|GTNHLib is outdated|Failure loading DH compat|Unknown error loading Distant Horizons compatibility|Failed to create shader rendering pipeline|Shader compilation failed|Unexpected error in afterLevelRenderEvent|java\\.lang\\.(NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError)' "$log" "$latest"; then
    echo "FAIL: fatal compatibility pattern found in logs" > "$out_dir/validation.txt"
    return 1
  fi
  if [[ "$(find "$out_dir/screenshots" -maxdepth 2 -name '*.png' 2>/dev/null | wc -l)" -lt 6 ]]; then
    echo "FAIL: missing checkpoint screenshots" > "$out_dir/validation.txt"
    return 1
  fi
  echo "PASS" > "$out_dir/validation.txt"
}

compare_pair() {
  local enabled_case="$1"
  local disabled_case="$2"
  local report="$RUN_ROOT/${enabled_case}_vs_${disabled_case}.txt"
  : > "$report"
  local passed=0
  local checked=0
  while IFS= read -r enabled_png; do
    local name
    name="$(basename "$enabled_png")"
    local disabled_png="$RUN_ROOT/$disabled_case/screenshots/$name"
    [[ -f "$disabled_png" ]] || continue
    checked=$((checked + 1))
    local metric
    metric="$(compare -metric MAE -crop 80%x35%+10%+10% "$enabled_png" "$disabled_png" null: 2>&1 || true)"
    local normalized
    normalized="$(printf '%s\n' "$metric" | sed -n 's/.*(\([0-9.][0-9.]*\)).*/\1/p' | tail -n 1)"
    printf '%s %s\n' "$name" "${normalized:-unknown}" >> "$report"
    awk "BEGIN { exit !(${normalized:-0} > 0.015) }" && passed=$((passed + 1)) || true
  done < <(find "$RUN_ROOT/$enabled_case/screenshots" -maxdepth 1 -name '*.png' | sort)

  if [[ "$checked" -eq 0 || "$passed" -eq 0 ]]; then
    echo "FAIL checked=$checked passed=$passed" >> "$report"
    return 1
  fi
  echo "PASS checked=$checked passed=$passed" >> "$report"
}

run_case() {
  local case_id="$1"
  local out_dir="$RUN_ROOT/$case_id"
  local stage_dir="$HARNESS_STAGE_ROOT/$case_id"
  mkdir -p "$out_dir"
  rm -rf "$stage_dir"
  mkdir -p "$stage_dir"
  touch "$out_dir/.case-start"
  restore_configs
  apply_case "$case_id" "$stage_dir"
  mkdir -p "$out_dir/config-before"
  cp -f "$MC_DIR/config/DistantHorizons.toml" "$out_dir/config-before/DistantHorizons.toml"
  cp -f "$MC_DIR/config/shaders.properties" "$out_dir/config-before/shaders.properties"
  cp -f "$MC_DIR/options.txt" "$out_dir/config-before/options.txt"

  $PRISM --launch "$INSTANCE_NAME" --show-window &
  local launcher_pid="$!"
  local deadline=$((SECONDS + TIMEOUT_SECONDS))
  while kill -0 "$launcher_pid" 2>/dev/null; do
    if [[ -f "$stage_dir/COMPLETE" || -f "$stage_dir/result.json" ]]; then
      break
    fi
    if (( SECONDS >= deadline )); then
      break
    fi
    sleep 5
  done
  if kill -0 "$launcher_pid" 2>/dev/null; then
    kill -TERM "$launcher_pid" 2>/dev/null || true
    sleep 3
    kill -KILL "$launcher_pid" 2>/dev/null || true
  fi
  pkill -TERM -f "gtnhDhHarness.outputDir=$stage_dir" 2>/dev/null || true
  wait "$launcher_pid" 2>/dev/null || true
  sleep 8
  collect_case_artifacts "$out_dir" "$stage_dir"
  scan_case_logs "$out_dir"
}

backup_configs
trap restore_configs EXIT

if [[ "$#" -gt 0 ]]; then
  cases=("$@")
else
  cases=(
    baseline_no_shaders
    dh_disabled_control
    low_overdraw
    cave_culling_off
    shaders_on
    shader_control_dh_disabled
  )
fi

for case_id in "${cases[@]}"; do
  echo "Running $case_id"
  run_case "$case_id"
done

if [[ -d "$RUN_ROOT/baseline_no_shaders" && -d "$RUN_ROOT/dh_disabled_control" ]]; then
  compare_pair baseline_no_shaders dh_disabled_control || true
fi
if [[ -d "$RUN_ROOT/shaders_on" && -d "$RUN_ROOT/shader_control_dh_disabled" ]]; then
  compare_pair shaders_on shader_control_dh_disabled || true
fi

restore_configs
echo "DH matrix run complete: $RUN_ROOT"
