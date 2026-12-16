#!/usr/bin/env bash
set +e

diag=app/build/outputs/androidTest-results/diagnostics
mkdir -p "$diag"
adb devices -l > "$diag/adb-devices-before.txt" 2>&1

device=""
sdk=""
for attempt in $(seq 1 30); do
    candidate=$(adb devices | awk '$2 == "device" {print $1; exit}')
    if [ -n "$candidate" ]; then
        candidate_sdk=$(adb -s "$candidate" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' | tr -d '\n')
        if [ "$candidate_sdk" = "30" ]; then
            device="$candidate"
            sdk="$candidate_sdk"
            break
        fi
    fi
    sleep 2
done
printf 'device=%s\napi_level=%s\n' "$device" "$sdk" > "$diag/device-readiness.txt"

if [ -z "$device" ]; then
    echo 'ADB preflight failed: no responsive API 30 device was available after 60 seconds.' | tee "$diag/preflight-failure.txt"
    test_status=42
else
    adb -s "$device" shell getprop > "$diag/getprop.txt" 2>&1
    adb -s "$device" shell cat /proc/meminfo > "$diag/meminfo-before.txt" 2>&1
    adb -s "$device" shell cat /proc/cpuinfo > "$diag/cpuinfo.txt" 2>&1
    adb -s "$device" shell settings put secure location_mode 0 > "$diag/location-disabled.txt" 2>&1
    adb -s "$device" logcat -c
    adb -s "$device" logcat -b main -b system -b crash -v threadtime > "$diag/logcat-stream.txt" 2>&1 &
    logcat_pid=$!
    sleep 2
    gradle --no-daemon --max-workers=1 connectedDebugAndroidTest > "$diag/gradle-instrumentation.log" 2>&1
    test_status=$?
    cat "$diag/gradle-instrumentation.log"
    adb -s "$device" shell cat /proc/meminfo > "$diag/meminfo-after.txt" 2>&1
    adb -s "$device" shell dumpsys activity processes > "$diag/activity-processes.txt" 2>&1
    adb -s "$device" shell dumpsys cpuinfo > "$diag/cpuinfo-after.txt" 2>&1
    adb -s "$device" logcat -b main -b system -b crash -d -t 12000 -v threadtime > "$diag/logcat-final.txt" 2>&1
    adb -s "$device" shell ls -l /data/anr > "$diag/anr-files.txt" 2>&1
    adb -s "$device" pull /data/anr "$diag/anr" > "$diag/anr-pull.txt" 2>&1
    kill "$logcat_pid" 2>/dev/null
    wait "$logcat_pid" 2>/dev/null
fi

python3 - "$diag" "$test_status" <<'PY'
import glob, os, sys

diag, status = sys.argv[1], int(sys.argv[2])
candidates = glob.glob('app/build/outputs/androidTest-results/connected/**/*.xml', recursive=True)
text = '\n'.join(open(p, errors='replace').read() for p in candidates if os.path.isfile(p))
logs = '\n'.join(open(p, errors='replace').read() for p in glob.glob(os.path.join(diag, 'logcat-*.txt')) if os.path.isfile(p))
started = 'TEST_METHOD_STARTED' in logs or 'TEST_METHOD_STARTED' in text
gadget_started = 'CALLING_GADGET_START' in logs or 'CALLING_GADGET_START' in text
gadget_returned = 'GADGET_START_RETURNED' in logs or 'GADGET_START_RETURNED' in text
system_watchdog = 'WATCHDOG KILLING SYSTEM PROCESS' in logs
gradle_log = open(os.path.join(diag, 'gradle-instrumentation.log'), errors='replace').read() if os.path.isfile(os.path.join(diag, 'gradle-instrumentation.log')) else ''
dependency_failure = any(marker in gradle_log for marker in ('Could not resolve ', 'No cached version of ', 'Could not find ', 'Could not GET '))
preflight_failure = os.path.isfile(os.path.join(diag, 'preflight-failure.txt'))
shell_unresponsive = 'ShellCommandUnresponsiveException' in gradle_log or 'Unknown API Level' in gradle_log or 'No compatible devices connected' in gradle_log
if status == 0 and started and gadget_started and gadget_returned:
    category = 'LIVE_GADGET_TEST_PASSED'
    detail = 'Test method started; native Gadget start was invoked and returned. Inspect JUnit for JavaScript event assertions.'
elif system_watchdog:
    category = 'EMULATOR_SYSTEM_SERVER_WATCHDOG_FAILURE'
    detail = 'Android system_server was killed by its watchdog before the Gadget test method started; this run does not test Gadget.'
elif dependency_failure:
    category = 'GRADLE_DEPENDENCY_RESOLUTION_FAILURE'
    detail = 'Gradle could not resolve/download a required dependency before the test method started; this run does not test Gadget.'
elif preflight_failure:
    category = 'ADB_OR_EMULATOR_READINESS_FAILURE'
    detail = 'ADB did not expose a responsive API 30 device after the preflight timeout; Gradle instrumentation was not started.'
elif shell_unresponsive:
    category = 'ADB_OR_EMULATOR_READINESS_FAILURE'
    detail = 'The emulator became unresponsive to ddmlib shell/property queries before the test method started; this run does not test Gadget.'
elif not started:
    category = 'EMULATOR_OR_INSTRUMENTATION_STARTUP_FAILURE'
    detail = 'TEST_METHOD_STARTED was not observed. This run does not test Gadget and is not a code-level Gadget failure.'
else:
    category = 'INSTRUMENTATION_OR_GADGET_CODE_FAILURE'
    detail = 'The test method started; inspect JUnit and logcat to locate the code/Gadget failure.'
with open(os.path.join(diag, 'classification.txt'), 'w') as f:
    f.write(f'category={category}\nexit_code={status}\ntest_method_started={started}\ngadget_start_invoked={gadget_started}\ngadget_start_returned={gadget_returned}\nsystem_server_watchdog={system_watchdog}\ngradle_dependency_failure={dependency_failure}\n{detail}\n')
with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as f:
    f.write('## Android instrumentation classification\n\n')
    f.write(f'- Category: **{category}**\n- Exit code: `{status}`\n- `TEST_METHOD_STARTED`: `{started}`\n- `CALLING_GADGET_START`: `{gadget_started}`\n- `GADGET_START_RETURNED`: `{gadget_returned}`\n- system_server watchdog: `{system_watchdog}`\n- Gradle dependency failure: `{dependency_failure}`\n\n{detail}\n')
print(open(os.path.join(diag, 'classification.txt')).read())
PY
exit "$test_status"
