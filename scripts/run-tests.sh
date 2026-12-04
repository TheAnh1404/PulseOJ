#!/usr/bin/env bash
# Compiles common, backend, frontend and executes JUnit 5 tests.
# Uses `mvn clean verify` when Maven is available, otherwise falls back to
# `javac --release 17` + JUnit ConsoleLauncher or JupiterTestEngine from ~/.m2/repository.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_common.sh
source "${SCRIPT_DIR}/_common.sh"

OFFLINE_MODE="true"
USE_MVN="true"
TEST_FILTER=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --offline)
            OFFLINE_MODE="true"
            shift
            ;;
        --online|--neon)
            OFFLINE_MODE="false"
            shift
            ;;
        --no-mvn)
            USE_MVN="false"
            shift
            ;;
        --test)
            if [[ $# -lt 2 ]]; then
                log_error "--test requires a class name or simple name"
                exit 1
            fi
            TEST_FILTER="$2"
            shift 2
            ;;
        -h|--help)
            cat <<EOF
Usage: $(basename "$0") [options]
  --offline       Run offline/mock test suite, skipping NeonConnectionTest (default)
  --online        Run full suite including NeonConnectionTest (requires .env)
  --neon          Alias for --online
  --no-mvn        Force javac --release 17 + ~/.m2/repository fallback even if mvn exists
  --test <Name>   Run only test class matching <Name> (e.g. CodeSandboxExecutorTest)
  -h, --help      Show this help message
EOF
            exit 0
            ;;
        *)
            log_error "Unknown option: $1"
            exit 1
            ;;
    esac
done

detect_jdk
log_info "Using JDK at ${JAVA_HOME} ($(${JAVAC_BIN} -version 2>&1))"

if [[ "$OFFLINE_MODE" == "true" ]]; then
    export PULSE_OFFLINE_MOCK_DB="true"
    log_info "Mode: OFFLINE mock test run (NeonConnectionTest skipped; pass --online to include it)"
else
    log_info "Mode: ONLINE test run (includes NeonConnectionTest using .env)"
fi

if [[ "$USE_MVN" == "true" ]] && has_mvn; then
    cd "$ROOT_DIR"
    mvn_args=(clean verify)
    if [[ -n "$TEST_FILTER" ]]; then
        mvn_args+=("-Dtest=${TEST_FILTER}")
    elif [[ "$OFFLINE_MODE" == "true" ]]; then
        mvn_args+=("-Dtest=!NeonConnectionTest")
    fi
    log_info "Running: mvn ${mvn_args[*]}"
    mvn "${mvn_args[@]}"
    mark_modules_compiled
    exit 0
fi

if [[ "$USE_MVN" == "true" ]]; then
    log_info "Maven (mvn) not found on PATH; using javac --release 17 + ~/.m2/repository fallback."
fi

compile_main_modules_javac

TEST_CP="${ROOT_DIR}/common/target/classes:${ROOT_DIR}/backend/target/classes:$(build_backend_jars):$(build_junit_jars)"
log_info "Compiling backend tests (javac --release 17)..."
compile_java_tree \
    "${ROOT_DIR}/backend/src/test/java" \
    "${ROOT_DIR}/backend/target/test-classes" \
    "$TEST_CP" \
    "${ROOT_DIR}/backend/src/test/resources"

FULL_TEST_CP="${ROOT_DIR}/backend/target/test-classes:${TEST_CP}"

# Prefer JUnit ConsoleLauncher if cached in ~/.m2/repository
CONSOLE_JAR="$(find "${M2_REPO}/org/junit/platform" -type f \( -name 'junit-platform-console-standalone-*.jar' -o -name 'junit-platform-console-*.jar' \) 2>/dev/null | sort_versions | tail -n 1 || true)"

cd "$ROOT_DIR"

if [[ -n "$CONSOLE_JAR" && -f "$CONSOLE_JAR" ]]; then
    log_info "Running JUnit tests via ConsoleLauncher (${CONSOLE_JAR})..."
    console_args=(execute --class-path "$FULL_TEST_CP" --scan-class-path "${ROOT_DIR}/backend/target/test-classes")
    if [[ -n "$TEST_FILTER" ]]; then
        console_args+=(--include-classname ".*${TEST_FILTER}.*")
    elif [[ "$OFFLINE_MODE" == "true" ]]; then
        console_args+=(--exclude-classname ".*NeonConnectionTest$")
    fi
    "$JAVA_BIN" -Dfile.encoding=UTF-8 -jar "$CONSOLE_JAR" "${console_args[@]}"
    exit 0
fi

# Fallback when ConsoleLauncher jar is not cached in ~/.m2/repository:
# Compile and run a lightweight JUnit 5 JupiterTestEngine runner in target/test-runner (gitignored).
RUNNER_DIR="${ROOT_DIR}/backend/target/test-runner"
rm -rf "$RUNNER_DIR"
mkdir -p "$RUNNER_DIR"

cat > "${RUNNER_DIR}/PulseTestRunner.java" <<'EOF'
import org.junit.jupiter.engine.JupiterTestEngine;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.DiscoveryFilter;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.EngineExecutionListener;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

public final class PulseTestRunner {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: PulseTestRunner <test-classes-dir> [offline=true|false] [filter]");
            System.exit(2);
        }

        Path testClassesDir = Path.of(args[0]);
        boolean offline = args.length >= 2 && Boolean.parseBoolean(args[1]);
        String filter = args.length >= 3 ? args[2] : "";

        List<Class<?>> testClasses = discoverTestClasses(testClassesDir, offline, filter);
        if (testClasses.isEmpty()) {
            System.err.println("No test classes matched in " + testClassesDir);
            System.exit(1);
        }

        List<ClassSelector> selectors = new ArrayList<>();
        for (Class<?> cls : testClasses) {
            selectors.add(DiscoverySelectors.selectClass(cls));
        }

        ConfigurationParameters configParams = new ConfigurationParameters() {
            @Override
            public Optional<String> get(String key) {
                return Optional.empty();
            }

            @Override
            public Optional<Boolean> getBoolean(String key) {
                return Optional.empty();
            }

            @Override
            public int size() {
                return 0;
            }

            @Override
            public Set<String> keySet() {
                return Set.of();
            }
        };

        EngineDiscoveryRequest discoveryRequest = new EngineDiscoveryRequest() {
            @Override
            @SuppressWarnings("unchecked")
            public <T extends DiscoverySelector> List<T> getSelectorsByType(Class<T> selectorType) {
                if (selectorType.isAssignableFrom(ClassSelector.class)) {
                    return (List<T>) selectors;
                }
                return Collections.emptyList();
            }

            @Override
            public <T extends DiscoveryFilter<?>> List<T> getFiltersByType(Class<T> filterType) {
                return Collections.emptyList();
            }

            @Override
            public ConfigurationParameters getConfigurationParameters() {
                return configParams;
            }
        };

        JupiterTestEngine engine = new JupiterTestEngine();
        TestDescriptor root = engine.discover(discoveryRequest, UniqueId.forEngine(engine.getId()));

        AtomicInteger passed = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger aborted = new AtomicInteger();
        AtomicInteger skipped = new AtomicInteger();
        List<String> failureDetails = Collections.synchronizedList(new ArrayList<>());

        EngineExecutionListener listener = new EngineExecutionListener() {
            @Override
            public void executionStarted(TestDescriptor descriptor) {
                if (!descriptor.isTest() && descriptor.getParent().isPresent()
                        && descriptor.getParent().get().getParent().isEmpty()) {
                    System.out.println("\n=== " + descriptor.getDisplayName() + " ===");
                }
            }

            @Override
            public void executionSkipped(TestDescriptor descriptor, String reason) {
                if (descriptor.isTest()) {
                    skipped.incrementAndGet();
                    System.out.println("  [SKIP] " + descriptor.getDisplayName() + " (" + reason + ")");
                }
            }

            @Override
            public void executionFinished(TestDescriptor descriptor, TestExecutionResult result) {
                if (descriptor.isTest()) {
                    switch (result.getStatus()) {
                        case SUCCESSFUL -> {
                            passed.incrementAndGet();
                            System.out.println("  [PASS] " + descriptor.getDisplayName());
                        }
                        case ABORTED -> {
                            aborted.incrementAndGet();
                            String msg = result.getThrowable().map(Throwable::getMessage).orElse("Assumed/Aborted");
                            System.out.println("  [SKIP] " + descriptor.getDisplayName() + " (" + msg + ")");
                        }
                        case FAILED -> {
                            failed.incrementAndGet();
                            Throwable t = result.getThrowable().orElse(null);
                            String msg = (t != null) ? (t.getClass().getSimpleName() + ": " + t.getMessage()) : "Failed";
                            System.out.println("  [FAIL] " + descriptor.getDisplayName() + " -> " + msg);
                            if (t != null) {
                                t.printStackTrace(System.out);
                            }
                            failureDetails.add(descriptor.getDisplayName() + " -> " + msg);
                        }
                    }
                } else if (result.getStatus() == TestExecutionResult.Status.FAILED) {
                    failed.incrementAndGet();
                    Throwable t = result.getThrowable().orElse(null);
                    String msg = (t != null) ? (t.getClass().getSimpleName() + ": " + t.getMessage()) : "Container failed";
                    System.out.println("  [FAIL-CONTAINER] " + descriptor.getDisplayName() + " -> " + msg);
                    if (t != null) {
                        t.printStackTrace(System.out);
                    }
                    failureDetails.add(descriptor.getDisplayName() + " -> " + msg);
                }
            }
        };

        long startMs = System.currentTimeMillis();
        engine.execute(ExecutionRequest.create(root, listener, configParams));
        long elapsedMs = System.currentTimeMillis() - startMs;

        int totalExecuted = passed.get() + failed.get() + aborted.get() + skipped.get();
        System.out.println("\n============================================================");
        System.out.printf("PulseOJ Test Summary (%d ms): Total=%d, Passed=%d, Failed=%d, Skipped/Assumed=%d%n",
                elapsedMs, totalExecuted, passed.get(), failed.get(), aborted.get() + skipped.get());
        System.out.println("============================================================");

        if (!failureDetails.isEmpty()) {
            System.out.println("Failures:");
            for (String f : failureDetails) {
                System.out.println("  - " + f);
            }
            System.exit(1);
        }
        if (totalExecuted == 0) {
            System.err.println("No tests were executed.");
            System.exit(1);
        }
    }

    private static List<Class<?>> discoverTestClasses(Path rootDir, boolean offline, String filter)
            throws IOException, ClassNotFoundException {
        List<String> classNames = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(rootDir)) {
            walk.filter(Files::isRegularFile)
                .map(p -> rootDir.relativize(p).toString())
                .filter(rel -> rel.endsWith("Test.class") && !rel.contains("$"))
                .sorted()
                .forEach(rel -> {
                    String fqcn = rel.substring(0, rel.length() - ".class".length())
                            .replace('/', '.')
                            .replace('\\', '.');
                    classNames.add(fqcn);
                });
        }

        List<Class<?>> classes = new ArrayList<>();
        for (String name : classNames) {
            if (!filter.isEmpty()) {
                if (!name.contains(filter)) {
                    continue;
                }
            } else if (offline && name.equals("com.vku.pulseoj.backend.db.NeonConnectionTest")) {
                System.out.println("[PulseOJ] Skipping " + name + " in offline mode.");
                continue;
            }
            classes.add(Class.forName(name));
        }
        return classes;
    }
}
EOF

"$JAVAC_BIN" --release 17 -encoding UTF-8 -cp "$FULL_TEST_CP" -d "$RUNNER_DIR" "${RUNNER_DIR}/PulseTestRunner.java"
"$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "${RUNNER_DIR}:${FULL_TEST_CP}" PulseTestRunner \
    "${ROOT_DIR}/backend/target/test-classes" \
    "$OFFLINE_MODE" \
    "$TEST_FILTER"
