#!/usr/bin/env bash
# Shared helper functions for PulseOJ build, test, and launcher scripts.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
M2_REPO="${MAVEN_REPO_LOCAL:-${M2_REPO:-$HOME/.m2/repository}}"

log_info() {
    printf '[PulseOJ] %s\n' "$*"
}

log_warn() {
    printf '[PulseOJ WARN] %s\n' "$*" >&2
}

log_error() {
    printf '[PulseOJ ERROR] %s\n' "$*" >&2
}

extract_java_major() {
    local javac_bin="$1"
    local ver_line major
    ver_line="$("$javac_bin" -version 2>&1 | head -n 1 || true)"
    # Matches "javac 17.0.x", "javac 21.0.x", "javac 25.0.4", or "javac 1.8.0"
    if [[ "$ver_line" =~ ([0-9]+)(\.[0-9]+)? ]]; then
        major="${BASH_REMATCH[1]}"
        if [[ "$major" == "1" && "$ver_line" =~ 1\.([0-9]+) ]]; then
            major="${BASH_REMATCH[1]}"
        fi
        printf '%s' "$major"
        return 0
    fi
    return 1
}

try_jdk_bin_dir() {
    local bin_dir="$1"
    [[ -n "$bin_dir" && -d "$bin_dir" ]] || return 1
    local javac_cand="$bin_dir/javac"
    local java_cand="$bin_dir/java"
    [[ -x "$javac_cand" && -x "$java_cand" ]] || return 1

    # Guard against macOS /usr/bin/javac stub when no system JDK is registered
    if ! "$javac_cand" -version >/dev/null 2>&1; then
        return 1
    fi
    if ! "$java_cand" -version >/dev/null 2>&1; then
        return 1
    fi

    local major
    major="$(extract_java_major "$javac_cand" || echo 0)"
    if [[ "$major" -ge 17 ]]; then
        JAVAC_BIN="$javac_cand"
        JAVA_BIN="$java_cand"
        JAVA_HOME="$(cd "$bin_dir/.." && pwd)"
        export JAVA_HOME
        export PATH="$bin_dir:$PATH"
        return 0
    fi
    return 1
}

detect_jdk() {
    JAVAC_BIN=""
    JAVA_BIN=""

    # 1. Explicit JAVA_HOME
    if [[ -n "${JAVA_HOME:-}" ]] && try_jdk_bin_dir "${JAVA_HOME}/bin"; then
        return 0
    fi

    # 2. javac on current PATH
    if command -v javac >/dev/null 2>&1; then
        local path_javac_dir
        path_javac_dir="$(cd "$(dirname "$(command -v javac)")" && pwd)"
        if try_jdk_bin_dir "$path_javac_dir"; then
            return 0
        fi
    fi

    # 3. macOS /usr/libexec/java_home
    if [[ -x "/usr/libexec/java_home" ]]; then
        local mac_home=""
        mac_home="$(/usr/libexec/java_home -v 17+ 2>/dev/null || /usr/libexec/java_home 2>/dev/null || true)"
        if [[ -n "$mac_home" ]] && try_jdk_bin_dir "${mac_home}/bin"; then
            return 0
        fi
    fi

    # 4. IDE embedded JRE/JDKs & standard JVM directories
    local pattern dir
    for pattern in \
        "$HOME/.antigravity-ide/extensions/redhat.java-"*"/jre/"*"/bin" \
        "$HOME/.vscode/extensions/redhat.java-"*"/jre/"*"/bin" \
        "/Library/Java/JavaVirtualMachines/"*"/Contents/Home/bin" \
        "$HOME/Library/Java/JavaVirtualMachines/"*"/Contents/Home/bin" \
        "/opt/homebrew/opt/openjdk@21/bin" \
        "/opt/homebrew/opt/openjdk@17/bin" \
        "/opt/homebrew/opt/openjdk/bin" \
        "/usr/local/opt/openjdk@21/bin" \
        "/usr/local/opt/openjdk@17/bin" \
        "/usr/lib/jvm/"*"/bin"
    do
        for dir in $pattern; do
            if try_jdk_bin_dir "$dir"; then
                return 0
            fi
        done
    done

    log_error "JDK 17+ not found. Set JAVA_HOME or install JDK 17+."
    return 1
}

has_mvn() {
    command -v mvn >/dev/null 2>&1
}

sort_versions() {
    if printf '1.0\n2.0\n' | sort -V >/dev/null 2>&1; then
        sort -V
    else
        sort
    fi
}

resolve_m2_jar() {
    local group_path="$1"
    local artifact_id="$2"
    local preferred_version="${3:-}"
    local base_dir="${M2_REPO}/${group_path}/${artifact_id}"

    if [[ ! -d "$base_dir" ]]; then
        log_error "Missing Maven artifact directory: ${base_dir}"
        return 1
    fi

    if [[ -n "$preferred_version" ]]; then
        local preferred_jar="${base_dir}/${preferred_version}/${artifact_id}-${preferred_version}.jar"
        if [[ -f "$preferred_jar" ]]; then
            printf '%s' "$preferred_jar"
            return 0
        fi
    fi

    local latest_ver
    latest_ver="$(find "$base_dir" -mindepth 1 -maxdepth 1 -type d -exec basename {} \; | sort_versions | tail -n 1 || true)"
    if [[ -n "$latest_ver" ]]; then
        local candidate="${base_dir}/${latest_ver}/${artifact_id}-${latest_ver}.jar"
        if [[ -f "$candidate" ]]; then
            printf '%s' "$candidate"
            return 0
        fi
    fi

    local any_jar
    any_jar="$(find "$base_dir" -type f -name '*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar' | sort_versions | tail -n 1 || true)"
    if [[ -n "$any_jar" && -f "$any_jar" ]]; then
        printf '%s' "$any_jar"
        return 0
    fi

    log_error "Could not find jar for ${group_path}:${artifact_id} in ${M2_REPO}"
    return 1
}

join_by_colon() {
    local IFS=':'
    printf '%s' "$*"
}

build_common_jars() {
    local jars=()
    jars+=("$(resolve_m2_jar org/slf4j slf4j-api 2.0.12)")
    join_by_colon "${jars[@]}"
}

build_backend_jars() {
    local jars=()
    jars+=("$(resolve_m2_jar org/postgresql postgresql 42.7.3)")
    jars+=("$(resolve_m2_jar com/zaxxer HikariCP 5.1.0)")
    jars+=("$(resolve_m2_jar org/mindrot jbcrypt 0.4)")
    jars+=("$(resolve_m2_jar io/github/cdimascio dotenv-java 3.0.0)")
    jars+=("$(resolve_m2_jar org/slf4j slf4j-api 2.0.12)")
    jars+=("$(resolve_m2_jar org/slf4j slf4j-simple 2.0.12)")
    # Optional transitive jar used by postgresql driver when present
    local checker_jar=""
    checker_jar="$(find "${M2_REPO}/org/checkerframework/checker-qual" -type f -name '*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null | sort_versions | tail -n 1 || true)"
    if [[ -n "$checker_jar" ]]; then
        jars+=("$checker_jar")
    fi
    join_by_colon "${jars[@]}"
}

build_frontend_jars() {
    local backend_cp
    backend_cp="$(build_backend_jars)"
    local jars=("$backend_cp")
    jars+=("$(resolve_m2_jar com/formdev flatlaf 3.4.1)")
    jars+=("$(resolve_m2_jar com/miglayout miglayout-core 11.3)")
    jars+=("$(resolve_m2_jar com/miglayout miglayout-swing 11.3)")
    jars+=("$(resolve_m2_jar com/fifesoft rsyntaxtextarea 3.4.0)")
    join_by_colon "${jars[@]}"
}

build_junit_jars() {
    local jars=()
    jars+=("$(resolve_m2_jar org/junit/jupiter junit-jupiter-api 5.10.2)")
    jars+=("$(resolve_m2_jar org/junit/jupiter junit-jupiter-engine 5.10.2)")
    jars+=("$(resolve_m2_jar org/junit/jupiter junit-jupiter-params 5.10.2)")
    jars+=("$(resolve_m2_jar org/junit/platform junit-platform-commons 1.10.2)")
    jars+=("$(resolve_m2_jar org/junit/platform junit-platform-engine 1.10.2)")
    jars+=("$(resolve_m2_jar org/opentest4j opentest4j 1.3.0)")
    jars+=("$(resolve_m2_jar org/apiguardian apiguardian-api 1.1.2)")
    join_by_colon "${jars[@]}"
}

copy_resources_dir() {
    local src_res="$1"
    local dst_dir="$2"
    if [[ -d "$src_res" ]]; then
        mkdir -p "$dst_dir"
        cp -R "$src_res"/. "$dst_dir"/
    fi
}

compile_java_tree() {
    local src_dir="$1"
    local out_dir="$2"
    local classpath="$3"
    local res_dir="${4:-}"

    rm -rf "$out_dir"
    mkdir -p "$out_dir"

    if [[ -n "$res_dir" ]]; then
        copy_resources_dir "$res_dir" "$out_dir"
    fi

    local sources_file
    sources_file="$(mktemp)"
    find "$src_dir" -type f -name '*.java' | sort > "$sources_file"

    if [[ ! -s "$sources_file" ]]; then
        rm -f "$sources_file"
        return 0
    fi

    local cmd=("$JAVAC_BIN" --release 17 -encoding UTF-8 -d "$out_dir")
    if [[ -n "$classpath" ]]; then
        cmd+=(-cp "$classpath")
    fi
    cmd+=("@${sources_file}")

    if ! "${cmd[@]}"; then
        rm -f "$sources_file"
        return 1
    fi
    rm -f "$sources_file"
}

module_needs_compile() {
    local module_name="$1"
    local classes_dir="${ROOT_DIR}/${module_name}/target/classes"
    local stamp_file="${ROOT_DIR}/${module_name}/target/.pulse_compile_stamp"

    if [[ ! -d "$classes_dir" || ! -f "$stamp_file" ]]; then
        return 0
    fi
    if [[ -z "$(find "$classes_dir" -type f -name '*.class' -print -quit 2>/dev/null)" ]]; then
        return 0
    fi

    local newer_file
    newer_file="$(find "${ROOT_DIR}/${module_name}/src/main" -type f -newer "$stamp_file" -print -quit 2>/dev/null || true)"
    if [[ -n "$newer_file" ]]; then
        return 0
    fi

    if [[ "${ROOT_DIR}/pom.xml" -nt "$stamp_file" || "${ROOT_DIR}/${module_name}/pom.xml" -nt "$stamp_file" ]]; then
        return 0
    fi

    return 1
}

mark_modules_compiled() {
    local mod
    for mod in common backend frontend; do
        mkdir -p "${ROOT_DIR}/${mod}/target"
        touch "${ROOT_DIR}/${mod}/target/.pulse_compile_stamp"
    done
}

compile_main_modules_javac() {
    local common_cp backend_cp frontend_cp
    common_cp="$(build_common_jars)"
    backend_cp="${ROOT_DIR}/common/target/classes:$(build_backend_jars)"
    frontend_cp="${ROOT_DIR}/common/target/classes:${ROOT_DIR}/backend/target/classes:$(build_frontend_jars)"

    log_info "Compiling common (javac --release 17)..."
    compile_java_tree "${ROOT_DIR}/common/src/main/java" "${ROOT_DIR}/common/target/classes" "$common_cp" "${ROOT_DIR}/common/src/main/resources"

    log_info "Compiling backend (javac --release 17)..."
    compile_java_tree "${ROOT_DIR}/backend/src/main/java" "${ROOT_DIR}/backend/target/classes" "$backend_cp" "${ROOT_DIR}/backend/src/main/resources"

    log_info "Compiling frontend (javac --release 17)..."
    compile_java_tree "${ROOT_DIR}/frontend/src/main/java" "${ROOT_DIR}/frontend/target/classes" "$frontend_cp" "${ROOT_DIR}/frontend/src/main/resources"

    mark_modules_compiled
}

ensure_main_compiled() {
    local force_compile="${1:-false}"
    local use_mvn="${2:-true}"

    if [[ "$force_compile" != "true" ]] \
        && ! module_needs_compile common \
        && ! module_needs_compile backend \
        && ! module_needs_compile frontend; then
        return 0
    fi

    if [[ "$use_mvn" == "true" ]] && has_mvn; then
        log_info "Compiling modules with Maven..."
        (cd "$ROOT_DIR" && mvn -q -DskipTests compile)
        mark_modules_compiled
    else
        compile_main_modules_javac
    fi
}

build_frontend_runtime_cp() {
    local use_mvn="${1:-true}"
    local classes_cp="${ROOT_DIR}/common/target/classes:${ROOT_DIR}/backend/target/classes:${ROOT_DIR}/frontend/target/classes"
    local cached_cp_file="${ROOT_DIR}/frontend/target/runtime.cp"

    if [[ "$use_mvn" == "true" ]] && has_mvn; then
        if [[ ! -f "$cached_cp_file" || "${ROOT_DIR}/pom.xml" -nt "$cached_cp_file" || "${ROOT_DIR}/frontend/pom.xml" -nt "$cached_cp_file" ]]; then
            mkdir -p "${ROOT_DIR}/frontend/target"
            if (cd "$ROOT_DIR" && mvn -q -pl frontend dependency:build-classpath -Dmdep.outputFile="$cached_cp_file" >/dev/null 2>&1); then
                :
            else
                rm -f "$cached_cp_file"
            fi
        fi
        if [[ -s "$cached_cp_file" ]]; then
            local mvn_deps
            mvn_deps="$(cat "$cached_cp_file")"
            printf '%s:%s' "$classes_cp" "$mvn_deps"
            return 0
        fi
    fi

    printf '%s:%s' "$classes_cp" "$(build_frontend_jars)"
}

launch_frontend_app() {
    local main_class="$1"
    local app_label="$2"
    shift 2

    local force_compile="false"
    local use_mvn="true"
    local pass_args=()

    while [[ $# -gt 0 ]]; do
        case "$1" in
            --compile|--rebuild)
                force_compile="true"
                shift
                ;;
            --no-mvn)
                use_mvn="false"
                shift
                ;;
            --offline)
                export PULSE_OFFLINE_MOCK_DB="true"
                shift
                ;;
            -h|--help)
                cat <<EOF
Usage: $(basename "$0") [options] [-- app-args...]
  --compile, --rebuild   Force recompilation before launching ${app_label}
  --offline              Set PULSE_OFFLINE_MOCK_DB=true (in-memory mock DB mode)
  --no-mvn               Skip Maven and use javac + ~/.m2/repository fallback
  -h, --help             Show this help message
EOF
                return 0
                ;;
            --)
                shift
                pass_args+=("$@")
                break
                ;;
            *)
                pass_args+=("$1")
                shift
                ;;
        esac
    done

    detect_jdk
    ensure_main_compiled "$force_compile" "$use_mvn"

    local runtime_cp
    runtime_cp="$(build_frontend_runtime_cp "$use_mvn")"

    cd "$ROOT_DIR"
    log_info "Launching ${app_label} (${main_class}) with JDK at ${JAVA_HOME}..."
    exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "$runtime_cp" "$main_class" "${pass_args[@]+"${pass_args[@]}"}"
}
