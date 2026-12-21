#!/usr/bin/env bash
set +e

diag=app/build/outputs/androidTest-results/diagnostics
mkdir -p "$diag"
timeout 15 adb devices -l > "$diag/adb-devices-before.txt" 2>&1

device=""
sdk=""
preflight_reason=""
stable_checks=0
for attempt in $(seq 1 180); do
    candidate=$(timeout 15 adb devices | awk '$2 == "device" {print $1; exit}')
    if [ -z "$candidate" ]; then
        preflight_reason="no adb device"
        stable_checks=0
        sleep 2
        continue
    fi
    candidate_sdk=$(timeout 15 adb -s "$candidate" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' | tr -d '\n')
    boot_completed=$(timeout 15 adb -s "$candidate" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | tr -d '\n')
    package_manager=$(timeout 30 adb -s "$candidate" shell cmd package list packages 2>/dev/null)
    package_manager_status=$?
    android_package=$(timeout 15 adb -s "$candidate" shell pm path android 2>/dev/null)
    android_package_status=$?
    device_state=$(timeout 15 adb -s "$candidate" get-state 2>/dev/null | tr -d '\r' | tr -d '\n')
    if [ "$candidate_sdk" = "30" ] && [ "$boot_completed" = "1" ] && \
       [ "$package_manager_status" -eq 0 ] && [ -n "$package_manager" ] && \
       [ "$android_package_status" -eq 0 ] && [ -n "$android_package" ] && \
       [ "$device_state" = "device" ]; then
        stable_checks=$((stable_checks + 1))
        preflight_reason="boot_completed=1 package_manager=ready sdk=30 stable_checks=$stable_checks"
        if [ "$stable_checks" -ge 3 ]; then
            device="$candidate"
            sdk="$candidate_sdk"
            break
        fi
    else
        stable_checks=0
        preflight_reason="sdk=$candidate_sdk boot_completed=$boot_completed package_manager_status=$package_manager_status android_package_status=$android_package_status device_state=$device_state"
    fi
    sleep 2
done
{
    printf 'device=%s\napi_level=%s\n' "$device" "$sdk"
    printf 'preflight_reason=%s\n' "$preflight_reason"
    printf 'stable_checks=%s\n' "$stable_checks"
} > "$diag/device-readiness.txt"

if [ -z "$device" ]; then
    echo "ADB preflight failed after 360 seconds: $preflight_reason" | tee "$diag/preflight-failure.txt"
    test_status=42
else
    timeout 30 adb -s "$device" shell getprop > "$diag/getprop.txt" 2>&1
    timeout 30 adb -s "$device" shell cat /proc/meminfo > "$diag/meminfo-before.txt" 2>&1
    timeout 30 adb -s "$device" shell cat /proc/cpuinfo > "$diag/cpuinfo.txt" 2>&1
    timeout 30 adb -s "$device" shell settings put secure location_mode 0 > "$diag/location-disabled.txt" 2>&1
    app_apk="app/build/outputs/apk/debug/app-debug.apk"
    test_apk="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    timeout 240 adb -s "$device" install -r -g "$app_apk" > "$diag/preflight-install-app.txt" 2>&1
    app_install_status=$?
    timeout 240 adb -s "$device" install -r -g "$test_apk" > "$diag/preflight-install-test.txt" 2>&1
    test_install_status=$?
    printf 'app_install_status=%s\ntest_install_status=%s\n' "$app_install_status" "$test_install_status" > "$diag/preflight-install-status.txt"
    if [ "$app_install_status" -ne 0 ] || [ "$test_install_status" -ne 0 ]; then
        echo 'ADB preflight failed: Package Manager could not install the built APKs.' | tee "$diag/preflight-failure.txt"
        test_status=43
    else
        # Refresh the host ADB server before Gradle/ddmlib performs its own device discovery.
        # The previous CI failure had an offline transport and "Unknown API Level" after boot preflight.
        {
            echo "Refreshing ADB server before instrumentation"
            adb kill-server
            sleep 1
            adb start-server
        } > "$diag/adb-server-refresh.txt" 2>&1
        timeout 90 adb -s "$device" wait-for-device > "$diag/adb-wait-for-device.txt" 2>&1
        refreshed_sdk=$(timeout 30 adb -s "$device" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' | tr -d '\n')
        refreshed_boot=$(timeout 30 adb -s "$device" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | tr -d '\n')
        refreshed_state=$(timeout 30 adb -s "$device" get-state 2>/dev/null | tr -d '\r' | tr -d '\n')
        refreshed_android=$(timeout 30 adb -s "$device" shell pm path android 2>/dev/null)
        if [ "$refreshed_sdk" != "30" ] || [ "$refreshed_boot" != "1" ] || [ "$refreshed_state" != "device" ] || [ -z "$refreshed_android" ]; then
            printf 'sdk=%s\nboot_completed=%s\nstate=%s\nandroid_package=%s\n' "$refreshed_sdk" "$refreshed_boot" "$refreshed_state" "$refreshed_android" > "$diag/adb-refresh-failure.txt"
            echo "ADB transport did not recover after server refresh; instrumentation was not started."
            test_status=44
        else
            # Reinstall after the refresh so Gradle and adb agree on the exact package state.
            timeout 240 adb -s "$device" install -r -g "$app_apk" > "$diag/post-refresh-install-app.txt" 2>&1
            app_refresh_status=$?
            timeout 240 adb -s "$device" install -r -g "$test_apk" > "$diag/post-refresh-install-test.txt" 2>&1
            test_refresh_status=$?
            if [ "$app_refresh_status" -ne 0 ] || [ "$test_refresh_status" -ne 0 ]; then
                echo "Post-refresh APK install failed; instrumentation was not started." | tee "$diag/adb-refresh-failure.txt"
                test_status=45
            else
                timeout 30 adb -s "$device" shell getprop sys.boot_completed > "$diag/post-install-boot-completed.txt" 2>&1
                timeout 60 adb -s "$device" shell cmd package list packages > "$diag/post-install-packages.txt" 2>&1
                timeout 30 adb -s "$device" get-state > "$diag/post-install-adb-state.txt" 2>&1
                timeout 30 adb -s "$device" logcat -c
                adb -s "$device" logcat -b main -b system -b crash -v threadtime > "$diag/logcat-stream.txt" 2>&1 &
                logcat_pid=$!
                sleep 2
                # Per-class bounded runs: a single unbounded
                # connectedDebugAndroidTest wedged the whole job to
                # its 45m cap (runs 50684076004, 50689030754), and
                # even 900s + retry exceeded the cap (50700683288).
                # Each class gets 360s; a timed-out class is
                # force-stopped and retried once only if the device
                # is still healthy and the script budget allows.
                script_start=$(date +%s)
                test_status=0
                for test_class in \
                    com.matheus.app.ApiKeyVaultInstrumentationTest \
                    com.matheus.app.LocalGadgetInstrumentationTest \
                    com.matheus.app.Scene3DWebViewInstrumentationTest; do
                    echo "=== $test_class $(date +%H:%M:%S) ===" >> "$diag/gradle-instrumentation.log"
                    timeout 360 gradle --no-daemon --max-workers=1 connectedDebugAndroidTest \
                        -Pandroid.testInstrumentationRunnerArguments.class="$test_class" \
                        >> "$diag/gradle-instrumentation.log" 2>&1
                    class_status=$?
                    echo "=== $test_class status=$class_status ===" >> "$diag/gradle-instrumentation.log"
                    if [ "$class_status" -eq 124 ]; then
                        timeout 30 adb -s "$device" shell am force-stop com.matheus.app >> "$diag/adb-reconnect.txt" 2>&1
                        timeout 30 adb -s "$device" shell am force-stop com.matheus.app.test >> "$diag/adb-reconnect.txt" 2>&1
                        retry_sdk=$(timeout 30 adb -s "$device" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' | tr -d '\n')
                        retry_boot=$(timeout 30 adb -s "$device" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | tr -d '\n')
                        elapsed=$(( $(date +%s) - script_start ))
                        echo "retry health $test_class: sdk=$retry_sdk boot=$retry_boot elapsed=${elapsed}s" >> "$diag/adb-reconnect.txt"
                        if [ "$retry_sdk" = "30" ] && [ "$retry_boot" = "1" ] && [ "$elapsed" -lt 900 ]; then
                            echo "=== $test_class retry ===" >> "$diag/gradle-instrumentation.log"
                            timeout 360 gradle --no-daemon --max-workers=1 connectedDebugAndroidTest \
                                -Pandroid.testInstrumentationRunnerArguments.class="$test_class" \
                                >> "$diag/gradle-instrumentation.log" 2>&1
                            class_status=$?
                            echo "=== $test_class retry status=$class_status ===" >> "$diag/gradle-instrumentation.log"
                        fi
                    fi
                    # Clean slate between classes: a wedged
                    # WebView activity must not poison the next.
                    timeout 30 adb -s "$device" shell am force-stop com.matheus.app >> "$diag/adb-reconnect.txt" 2>&1
                    if [ "$class_status" -ne 0 ]; then test_status=$class_status; fi
                done
                cat "$diag/gradle-instrumentation.log"
                timeout 30 timeout 30 adb -s "$device" shell cat /proc/meminfo > "$diag/meminfo-after.txt" 2>&1
                timeout 60 adb -s "$device" shell dumpsys activity processes > "$diag/activity-processes.txt" 2>&1
                timeout 60 adb -s "$device" shell dumpsys cpuinfo > "$diag/cpuinfo-after.txt" 2>&1
                timeout 60 adb -s "$device" logcat -b main -b system -b crash -d -t 12000 -v threadtime > "$diag/logcat-final.txt" 2>&1
                timeout 30 adb -s "$device" shell ls -l /data/anr > "$diag/anr-files.txt" 2>&1
                timeout 60 adb -s "$device" pull /data/anr "$diag/anr" > "$diag/anr-pull.txt" 2>&1
                timeout 120 adb -s "$device" bugreport "$diag/bugreport" > "$diag/bugreport.txt" 2>&1
                kill "$logcat_pid" 2>/dev/null
                for _ in 1 2 3 4 5; do kill -0 "$logcat_pid" 2>/dev/null || break; sleep 1; done
                kill -9 "$logcat_pid" 2>/dev/null
            fi
        fi
    fi
fi

python3 - "$diag" "${test_status:-42}" <<'PY'
import glob, os, sys

diag, status = sys.argv[1], int(sys.argv[2])
def read(path):
    try:
        with open(path, errors='replace') as f: return f.read()
    except OSError: return ''

candidates = glob.glob('app/build/outputs/androidTest-results/connected/**/*.xml', recursive=True)
text = '\n'.join(read(p) for p in candidates)
logs = '\n'.join(read(p) for p in glob.glob(os.path.join(diag, 'logcat-*.txt')))
gradle_log = read(os.path.join(diag, 'gradle-instrumentation.log'))
all_text = gradle_log + '\n' + logs + '\n' + text
started = 'TEST_METHOD_STARTED' in all_text
gadget_started = 'CALLING_GADGET_START' in all_text
gadget_returned = 'GADGET_START_RETURNED' in all_text
system_watchdog = any(x in all_text for x in ('WATCHDOG KILLING SYSTEM PROCESS', 'Watchdog: *** WATCHDOG KILLING SYSTEM PROCESS'))
system_server_crash = 'system_server' in all_text and any(x in all_text for x in ('FATAL EXCEPTION', 'Fatal signal', 'Process: system_server'))
dependency_failure = any(marker in gradle_log for marker in ('Could not resolve ', 'No cached version of ', 'Could not find ', 'Could not GET '))
api_level_one = 'API level=1' in all_text or 'API level = 1' in all_text
split_install_failure = any(marker in all_text for marker in ('Cannot install split APKs', 'Failed to install split APK(s)', 'Failed to install split APKs'))
emulator_console_failure = 'Failed to start Emulator console' in all_text
android_api_compatibility_failure = any(marker in all_text for marker in ('No virtual method readNBytes', 'NoSuchMethodError'))
shell_unresponsive = any(marker in all_text for marker in ('ShellCommandUnresponsiveException', 'Unknown API Level', 'No compatible devices connected'))
adb_unstable = any(marker in all_text for marker in ('device offline', 'device unauthorized', 'transport error', 'cannot connect to daemon'))
preflight_failure = any(os.path.isfile(os.path.join(diag, name)) for name in ('preflight-failure.txt', 'adb-refresh-failure.txt'))
if status == 0 and started and gadget_started and gadget_returned:
    category, detail = 'LIVE_GADGET_TEST_PASSED', 'Test method started; native Gadget start was invoked and returned. Inspect JUnit for JavaScript, reload, and stop assertions.'
elif system_watchdog:
    category, detail = 'EMULATOR_SYSTEM_SERVER_WATCHDOG_FAILURE', 'Android system_server was killed by its watchdog before the Gadget test method started.'
elif system_server_crash:
    category, detail = 'EMULATOR_SYSTEM_SERVER_CRASH', 'The logs contain a system_server crash before the Gadget test method started.'
elif android_api_compatibility_failure:
    category, detail = 'ANDROID_RUNTIME_API_INCOMPATIBILITY', 'Instrumentation reached app code but called a Java API unavailable on the emulator Android version.'
elif api_level_one or split_install_failure:
    category, detail = 'DDMLIB_DEVICE_API_MISMATCH_INSTALL_FAILURE', 'ddmlib reported API level=1 or failed split APK installation while ADB preflight reported API 30.'
elif emulator_console_failure and not started:
    category, detail = 'EMULATOR_CONSOLE_START_FAILURE', 'The emulator console failed before instrumentation reached the test method.'
elif shell_unresponsive:
    category, detail = 'ADB_OR_EMULATOR_READINESS_FAILURE', 'The emulator became unresponsive to ddmlib shell/property queries before the test method started.'
elif adb_unstable:
    category, detail = 'ADB_TRANSPORT_INSTABILITY', 'ADB reported an offline, unauthorized, or transport-level failure.'
elif dependency_failure:
    category, detail = 'GRADLE_DEPENDENCY_RESOLUTION_FAILURE', 'Gradle could not resolve or download a required dependency.'
elif preflight_failure:
    category, detail = 'ADB_OR_EMULATOR_READINESS_FAILURE', 'The strengthened boot, Package Manager, or APK-install preflight failed.'
elif not started:
    category, detail = 'EMULATOR_OR_INSTRUMENTATION_STARTUP_FAILURE', 'TEST_METHOD_STARTED was not observed.'
else:
    category, detail = 'INSTRUMENTATION_OR_GADGET_CODE_FAILURE', 'The test method started; inspect JUnit and logcat to locate the code or Gadget failure.'
out = [f'category={category}', f'exit_code={status}', f'test_method_started={started}', f'gadget_start_invoked={gadget_started}', f'gadget_start_returned={gadget_returned}', f'system_server_watchdog={system_watchdog}', f'system_server_crash={system_server_crash}', f'api_level_one={api_level_one}', f'split_install_failure={split_install_failure}', f'emulator_console_failure={emulator_console_failure}', f'android_api_compatibility_failure={android_api_compatibility_failure}', f'shell_unresponsive={shell_unresponsive}', f'adb_unstable={adb_unstable}', f'gradle_dependency_failure={dependency_failure}', detail + '\n']
with open(os.path.join(diag, 'classification.txt'), 'w') as f: f.write('\n'.join(out))
summary = os.environ.get('GITHUB_STEP_SUMMARY')
if summary:
    with open(summary, 'a') as f: f.write('## Android instrumentation classification\n\n' + '\n'.join('- ' + x for x in out[:-1]) + '\n\n' + detail + '\n')
print('\n'.join(out))
print('::notice title=Instrumentation classification::' + ' | '.join(out[:-1]))
import re as _re
import xml.etree.ElementTree as _ET
def _esc(s):
    return str(s).replace('%', '%25').replace('\r', ' ').replace('\n', ' | ')
_summary = []
for _p in candidates:
    try:
        _root = _ET.parse(_p).getroot()
    except Exception as _e:
        _summary.append(os.path.basename(_p) + ':unparseable:' + str(_e)[:120])
        continue
    _summary.append('%s tests=%s failures=%s errors=%s skipped=%s' % (
        os.path.basename(_p), _root.get('tests'), _root.get('failures'),
        _root.get('errors'), _root.get('skipped')))
    for _tc in _root.iter('testcase'):
        for _tag in ('failure', 'error'):
            _el = _tc.find(_tag)
            if _el is not None:
                _msg = (_el.get('message') or '') + ' ' + (_el.text or '')
                print('::error title=Failed instrumentation test::' + _esc(
                    (_tc.get('classname') or '') + '.' + (_tc.get('name') or '') +
                    ': ' + _msg.strip())[:900])
print('::notice title=Instrumentation XML summary::' + _esc(
    'files=%d ' % len(candidates) + '; '.join(_summary))[:900])
_failed_lines = [ln.strip() for ln in gradle_log.splitlines()
                 if ('FAILED' in ln or 'tests completed' in ln or
                     'There were failing tests' in ln or 'Execution failed' in ln)]
print('::notice title=Gradle instrumentation tail::' + _esc(
    ' || '.join(_failed_lines[-6:]) or
    'no FAILED lines; last: ' + ' || '.join(gradle_log.strip().splitlines()[-3:]))[:900])
PY
exit "${test_status:-42}"
