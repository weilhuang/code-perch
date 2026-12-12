"""在新的配置中从发行 ZIP 安装插件，通过原生菜单打开窗口。"""
import csv
import io
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile

sdk, archive, output = map(lambda name: Path(name).resolve(), sys.argv[1:4])
output.mkdir(parents=True, exist_ok=True)
run = Path(tempfile.mkdtemp(prefix="install-", dir=output))
config = run / "config"
plugins = config / "plugins"
plugins.mkdir(parents=True)
zip_digest = hashlib.sha256(archive.read_bytes()).hexdigest()
scenario = sys.argv[4] if len(sys.argv) > 4 else "window"
language_test = scenario in {"language", "language-upgrade", "review-picker"}
first_archive = Path(sys.argv[5]).resolve() if scenario == "language-upgrade" else archive
from language_test import plugin_version, workspace
empty_label = "Start a source review" if workspace(first_archive) else "No saved questions"
if not language_test:
    from presentation_test import set_plugin_language
    set_plugin_language(config, "en")
partial_frame_info = {"exception-file-only":"source", "exception-line-only":"lines", "exception-no-location":"none"}
frame_scenarios = {"frame", "frame-menu", "frame-overload", "frame-loaders", "exception-all", "exception-thread", *partial_frame_info}
reply_audit = scenario in {"reply-audit", "reply-baseline", "focus-audit", "focus-baseline"}
if not language_test and not reply_audit and scenario not in frame_scenarios and scenario not in {"trace-site", "probe-hotswap", "reading-audit", "reconnect-experiment", "coverage-window", "coverage-window-duplicate", "linked-window", "method-calls", "frame-reconnect", "frame-hotswap", "watch-window", "paused-experiment", "route-experiment", "manual-experiment", "test-run-results", "test-caller", "branch-recording", "async-timing", "replica-recording", "boundary-recording", "async-links", "pooled-recording", "pooled-unsupported", "transaction-recording", "method-recording", "receipt-replay", "update-to-database", "fixture-database", "database-unavailable", "cited-presentation", "citation-details", "branch-pair", "revision-interval", "selection-index", "selection-index-drift", "git-history", "git-rename", "git-delete", "merge-first", "merge-second", "merge-parents", "window", "disk", "review", "branch", "no-mcp", "method", "relations", "presentation",
                    "shared-library", "shared-rebind", "reviewed-calls", "library-follow", "mcp", "routing", "host", "selection-performance", "document", "runtime-review",
                    "comparison-sites", "recording-coverage", "provenance", "recordings", "local-run", "java", "diff", "diff-index", "diff-unsaved", "diff-left",
                    "binary", "binary-symbols", "missing-batch", "library-recovery", "runtime-site", "diff-multiroot", "missing-counts", "multi-release"}:
    raise SystemExit(f"Unknown IDE verification scenario: {scenario}")
disk_install = language_test or reply_audit or scenario in ("trace-site", "branch", "cited-presentation", "probe-hotswap", "reading-audit", "disk", "watch-window", "selection-performance", "reconnect-experiment", "frame-hotswap", "frame-reconnect", "method-calls", "linked-window", "coverage-window", "coverage-window-duplicate")
if not disk_install:
    with zipfile.ZipFile(archive) as package:
        package.extractall(plugins)
project = run / "order-review"
shutil.copytree(Path(__file__).resolve().parents[1] / "fixtures/order-review/src", project / "src")
if disk_install:
    # 启动前备好一份短名副本，原生选择器能从项目目录直接选到它。
    shutil.copyfile(first_archive, project / "Perch.zip")
    assert hashlib.sha256((project / "Perch.zip").read_bytes()).hexdigest() == hashlib.sha256(first_archive.read_bytes()).hexdigest()
if scenario in ("trace-site", "review", "branch", "no-mcp", "method", "route-experiment", "reconnect-experiment") and (sdk / "build.txt").read_text().strip().startswith("IU-263."):
    # 为原生“关闭全部通知”配置测试快捷键，避免首次启动的通知遮挡面板。
    options = config / "options"
    options.mkdir(exist_ok=True)
    keymaps = config / "keymaps"
    keymaps.mkdir(exist_ok=True)
    (keymaps / "CodePerchFixture.xml").write_text('''<keymap version="1" name="CodePerchFixture" parent="$default">
        <action id="CloseAllNotifications"><keyboard-shortcut first-keystroke="control alt shift F9"/></action>
    </keymap>''')
    (options / "keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="CodePerchFixture"/></component></application>')
if scenario == "probe-hotswap":
    import probe_hotswap_test
    probe_hashes = probe_hotswap_test.prepare(project, config, run)
if scenario == "reading-audit" or reply_audit or language_test:
    import reading_audit
    reading_audit.prepare(project, config, focus_audit=language_test or scenario in {"focus-audit", "focus-baseline"})
if scenario in {"citation-details", "cited-presentation"}:
    import citation_test
    citation_test.prepare(config)
if scenario == "update-to-database":
    import database_test, provenance_test
    order_database = database_test.prepare(project, config, launch_in_ide=True)
    fixture_recordings = provenance_test.prepare(project, config, "build/codeperch-fixture")
if scenario in {"fixture-database", "database-unavailable"}:
    import database_test
    order_database = database_test.prepare(project, config, scenario == "database-unavailable")
if scenario == "presentation":
    import presentation_test
    presentation_test.keymap(config)
if scenario in ("no-mcp", "method", "relations", "disk", "presentation", "library-follow"):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\n")
if scenario in ("mcp", "routing", "host"):
    import mcp_test
    if scenario == "host":
        import host_test
        port = mcp_test.prepare(config, host_test.HOST_TOOLS)
    else:
        port = mcp_test.prepare(config)
if scenario in ("branch-pair", "revision-interval"):
    import interval_test
    refs = interval_test.prepare(project, config)
if scenario == "relations":
    import relations_test
    relations_test.prepare(project)
if scenario == "selection-performance":
    import selection_performance_test
    selection_performance_test.prepare(project, config)
if scenario in ("selection-index", "selection-index-drift"):
    import index_selection_test
    index_selection_test.prepare(config)
if scenario == "document":
    import document_test
    document_test.prepare(config)
if scenario == "frame-reconnect":
    import reconnect_frame_test
    reconnect_frame_test.prepare(project, config)
if scenario == "frame-hotswap":
    import hotswap_frame_test
    hotswap_frame_test.prepare(project, config)
if scenario in frame_scenarios:
    import frame_test
    frame_policies = {"exception-all":"ALL", "exception-thread":"THREAD", "exception-file-only":"THREAD",
                      "exception-line-only":"THREAD", "exception-no-location":"ALL"}
    frame_policy = frame_policies.get(scenario)
    debug_info = partial_frame_info.get(scenario, "source,lines")
    frame_test.prepare(project, config, frame_policy, scenario == "frame-overload", scenario == "frame-loaders", debug_info)
if scenario == "reconnect-experiment":
    import reconnect_experiment_test
    reconnect_experiment_test.prepare(project, config)
if scenario in ("linked-window", "coverage-window", "coverage-window-duplicate"):
    import linked_window_test, method_calls_test, measurement_resources
    method_calls_test.prepare(project, config)
    at_launch = None
    if scenario.startswith("coverage-window"):
        import coverage_agent_test
        coverage_session = coverage_agent_test.prepare(project, duplicate_watch=scenario == "coverage-window-duplicate")
        at_launch = lambda launch: coverage_agent_test.launch_check(project, launch)
if scenario == "method-calls":
    import method_calls_test
    method_calls_test.prepare(project, config)
if scenario == "watch-window":
    import watch_window_test
    watch_window_test.prepare(project, config)
if scenario == "paused-experiment":
    import paused_experiment_test
    paused_experiment_test.prepare(project, config)
if scenario == "route-experiment":
    import route_experiment_test
    route_experiment_test.prepare(project, config)
if scenario == "manual-experiment":
    import manual_experiment_test
    manual_experiment_test.prepare(project, config)
if scenario == "test-run-results":
    import native_junit_results
    junit_fixture = native_junit_results.prepare(project, config)
if scenario == "test-caller":
    import native_test_caller
    junit_fixture = native_test_caller.prepare(project, config)
if scenario == "branch-recording":
    import branch_recording_test
    branch_points = branch_recording_test.prepare(run, project, config)
if scenario == "async-timing":
    import async_timing_test
    async_samples = async_timing_test.prepare(run, project, config)
if scenario == "async-links":
    import async_links_test
    async_facts = async_links_test.prepare(run, config)
if scenario == "method-recording":
    import method_recording_test
    method_facts = method_recording_test.prepare(run, config)
if scenario in {"pooled-recording", "pooled-unsupported"}:
    import pooled_recording_test
    pooled_truth = pooled_recording_test.prepare(run, config)
if scenario == "replica-recording":
    import replica_recording_test
    replica_facts = replica_recording_test.prepare(run, config)
if scenario == "boundary-recording":
    import boundary_recording_test
    boundary_facts = boundary_recording_test.prepare(run, config)
if scenario == "transaction-recording":
    import transaction_recording_test
    tx_facts = transaction_recording_test.prepare(run, config)
if scenario == "receipt-replay":
    import receipt_replay_test
    replay_root = receipt_replay_test.prepare(project, config)
if scenario == "trace-site":
    import trace_site_test
    fixture_recordings = trace_site_test.prepare(project, config)
if scenario in ("provenance", "runtime-review", "runtime-site", "recording-coverage", "comparison-sites"):
    import provenance_test
    fixture_recordings = provenance_test.prepare(project, config)
    if scenario in ("recording-coverage", "comparison-sites"):
        import recording_coverage_test
        external_recordings = recording_coverage_test.prepare(run)
if scenario in ("recordings", "missing-batch", "missing-counts"):
    import recording_test
    recording_inputs = recording_test.prepare(run, config, scenario != "missing-counts")
if scenario == "local-run":
    import local_run_test
    local_run_test.prepare(project, config)
if scenario == "method":
    import method_test
    method_test.prepare(project)
if scenario in ("binary", "binary-symbols"):
    import binary_test
    binary_test.prepare(project, config)
if scenario in {"git-history", "git-rename", "git-delete", "merge-first", "merge-second", "merge-parents"}:
    import history_test
    history = history_test.prepare(project, config, scenario)
if scenario == "multi-release":
    import mr_test
    archive_evidence = mr_test.prepare(project, config)
if scenario == "java":
    import java_test
    java_test.prepare(project)
if scenario in ("library-follow", "library-recovery", "reviewed-calls", "shared-library", "shared-rebind"):
    import library_follow_test
    baseline = library_follow_test.prepare(project, config)
    if scenario in ("shared-library", "shared-rebind"):
        import shared_library_test
        shared_library_test.attach_same_jar(project)
if scenario in ("diff", "diff-left", "diff-index", "diff-multiroot", "diff-unsaved"):
    import diff_test
    baseline = diff_test.prepare(project, nested=scenario in ("diff-left", "diff-multiroot"), staged=scenario in {"diff-index", "diff-unsaved"},
                                 second_root=scenario == "diff-multiroot")
    if scenario == "diff-unsaved":
        import history_test
        history_test.diff_shortcut(config)
        # 只观察已跟踪的订单源码，隐藏临时 IDEA 模块与本地生成物。
        with (project / ".git/info/exclude").open("a") as ignores:
            ignores.write("\n*\n")
    if scenario in {"diff-index", "diff-unsaved"}:
        options = config / "options"
        options.mkdir(exist_ok=True)
        (options / "git.xml").write_text('<application><component name="Git.Application.Settings"><option name="STAGING_AREA_ENABLED" value="true"/></component></application>')
confirm_project = reply_audit or language_test or scenario == "trace-site"
properties = run / "idea.properties"
properties.write_text("\n".join([
    f"idea.config.path={config}", f"idea.system.path={run / 'system'}",
    f"idea.log.path={run / 'log'}", f"idea.plugins.path={plugins}",
    *([] if confirm_project else ["idea.trust.all.projects=true"]), "idea.initially.ask.config=false",
    "jb.consents.confirmation.enabled=false", "ide.show.tips.on.startup.default.value=false",
]))
if scenario in ("selection-index", "selection-index-drift"):
    with properties.open("a") as opts:
        opts.write("\nidea.is.internal=true\n")
env = os.environ.copy()
env["IDEA_PROPERTIES"] = str(properties)
env.pop("JAVA_TOOL_OPTIONS", None)
for kind in ("CACHE", "CONFIG", "DATA", "STATE"):
    env[f"XDG_{kind}_HOME"] = str(run / kind.lower())
options = run / "idea.vmoptions"
options.write_text((sdk / "bin/idea64.vmoptions").read_text() + f"\n-Duser.home={run}\n-Xmx1536m\n")
if scenario == "focus-audit":
    focus_log = run / "focus-logging.properties"
    focus_log.write_text(".level=WARNING\njava.awt.focus.level=FINEST\n")
    with options.open("a") as opts:
        opts.write(f"\n-Djava.util.logging.config.file={focus_log}\n")
env["IDEA_VM_OPTIONS"] = str(options)

def xdo(*args):
    return subprocess.check_output(["xdotool", *args], text=True).strip()

def screen():
    image = run / "window.png"
    subprocess.run(["import", "-window", "root", str(image)], check=True)
    return subprocess.check_output(["tesseract", str(image), "stdout", "--psm", "11"], stderr=subprocess.DEVNULL, text=True, env={**os.environ, "OMP_THREAD_LIMIT": "1"})

def wait_for(check, seconds, failure):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if process.poll() is not None:
            raise RuntimeError(f"IDE exited with {process.returncode}")
        if check():
            return
        time.sleep(1)
    raise RuntimeError(f"{failure}: {run}")

def project_window():
    visible = screen()
    if "Islands Theme" in visible or "Quick Tour" in visible:
        xdo("mousemove", "720", "650", "click", "1")
        return False
    if confirm_project and "preview in safe mode" in visible.lower() and "order-review" in visible.lower():
        # 两版 1440×900 实拍中的单项目按钮。父目录的信任选项保持默认未选。
        xdo("mousemove", "675", "518", "click", "1")
        return False
    matches = subprocess.run(["xdotool", "search", "--onlyvisible", "--name", "order-review"], capture_output=True, text=True)
    if matches.returncode == 0:
        xdo("windowfocus", matches.stdout.splitlines()[-1])
        return True
    if "JETBRAINS USER AGREEMENT" in visible:
        if os.getenv("CODEPERCH_ACCEPT_JB_V2") == "1" and "Version 2.0" in visible and "April 10, 2025" in visible:
            xdo("mousemove", "462", "612", "click", "1", "mousemove", "958", "651", "click", "1")
        return False
    return "External Libraries" in visible and "Scratches and Consoles" in visible

def menu_word(label, x_min, x_max):
    screen()
    menu = run / "menu.png"
    subprocess.run(["convert", str(run / "window.png"), "-crop", "360x750+365+52", "-resize", "300%",
                    "-colorspace", "Gray", "-negate", "-auto-level", str(menu)], check=True)
    data = subprocess.check_output(["tesseract", str(menu), "stdout", "--psm", "11", "tsv"],
                                   text=True, stderr=subprocess.DEVNULL, env={**os.environ, "OMP_THREAD_LIMIT": "1"})
    for item in csv.DictReader(io.StringIO(data), delimiter="\t"):
        x = 365 + int(item["left"]) // 3
        if item["text"].strip().lower() == label.lower() and x_min <= x <= x_max:
            xdo("mousemove", str(x + int(item["width"]) // 6), str(52 + int(item["top"]) // 3 + int(item["height"]) // 6))
            return True
    return False

def panel_visible(expected):
    visible = screen()
    if (scenario in ("trace-site", "review", "branch", "no-mcp", "method")
            and (sdk / "build.txt").read_text().strip().startswith("IU-263.")
            and any(label in visible.lower() for label in ("cannot update plugin", "automatic error reporting is now on",
                                                           "unable to identify where codeperch"))):
        # 263 会在项目重开后异步弹出通知，挡住返回原行的操作。
        xdo("key", "ctrl+alt+shift+F9")
        time.sleep(0.5)
        visible = screen()
    # 重开后，插件更新通知也可能包含产品名。窗口标题只在工具栏区域判断。
    title_only = expected == "CodePerch"
    if not title_only and expected.lower() in visible.lower():
        return True
    panel = run / "panel.png"
    region = "790x74+600+52" if title_only else "465x805+925+55"
    subprocess.run(["convert", str(run / "window.png"), "-crop", region, "-resize", "250%",
                    "-colorspace", "Gray", "-negate", "-auto-level", str(panel)], check=True)
    label = subprocess.check_output(["tesseract", str(panel), "stdout", "--psm", "11"], text=True,
                                   stderr=subprocess.DEVNULL, env={**os.environ, "OMP_THREAD_LIMIT": "1"})
    return expected.lower() in label.lower()

def open_window(expected):
    wait_for(project_window, 180, "Project window missing")
    time.sleep(5)
    if "Islands Theme" in screen() or "Quick Tour" in screen():
        xdo("mousemove", "720", "650", "click", "1")
    if scenario in ("trace-site", "review", "branch", "no-mcp", "method", "route-experiment") and (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        xdo("key", "ctrl+alt+shift+F9")
    if panel_visible(expected):
        return
    opened = False
    for attempt in range(4):
        xdo("key", "Escape", "Escape")
        xdo("mousemove", "127", "37", "click", "1")
        time.sleep(0.6)
        xdo("mousemove", "184", "72")
        time.sleep(1)
        if menu_word("CodePerch", 250, 650):
            xdo("click", "1")
            time.sleep(1)
            if panel_visible(expected):
                opened = True
                break
        time.sleep(2)
    if not opened:
        raise RuntimeError(f"CodePerch tool window missing: {run}")

def launch(folder, log):
    return subprocess.Popen([sdk / "bin/idea", folder], env=env, stdout=log, stderr=log, start_new_session=True)

def stop_ide(instance):
    if instance.poll() is None:
        os.killpg(instance.pid, signal.SIGTERM)
        try:
            instance.wait(20)
        except subprocess.TimeoutExpired:
            os.killpg(instance.pid, signal.SIGKILL)
            instance.wait(10)

with (run / "startup.txt").open("w") as log:
    process = launch(project, log)
    try:
        if disk_install:
            import install_test
            wait_for(project_window, 180, "Project window missing")
            if confirm_project:
                # 项目标题可能先于单项目信任提示出现，待真实工程树加载后再打开设置。
                def fixture_tree():
                    if not project_window():
                        return False
                    # 只识别左侧工程树，避免欢迎页或右侧通知拆散相邻文字。
                    crop = subprocess.check_output(["convert", str(run / "window.png"), "-crop",
                           "360x300+32+55", "+repage", "-resize", "200%", "-colorspace", "Gray",
                           "-auto-level", "png:-"])
                    text = subprocess.run(["tesseract", "stdin", "stdout", "--psm", "6"],
                                          input=crop, capture_output=True, check=True).stdout.lower()
                    return (b"perch.zip" in text or b"order-review" in text) and b"external libraries" in text
                wait_for(fixture_tree, 150, "Synthetic project tree did not open")
            time.sleep(5)
            if install_test.install(first_archive, plugins, run, xdo, screen, wait_for):
                stop_ide(process)
                process = launch(project, log)
                wait_for(project_window, 150, "Project did not reopen after plugin installation")
            install_test.verify_install(first_archive, plugins)
        if not language_test:
            open_window(empty_label)
        record = {
            "realIDE": True, "build": (sdk / "build.txt").read_text().strip(),
            "zipSha256": zip_digest,
            "entry": "View > Tool Windows > CodePerch", "observed": empty_label,
        }
        if disk_install:
            record["installMethod"] = "Settings > Plugins > Install Plugin from Disk"
        if language_test:
            import language_test as language_ui
            def restart():
                global process
                stop_ide(process)
                if scenario in ("review-picker", "language-upgrade"):
                    (config / "options/laf.xml").write_text(
                        '<application><component name="LafManager"><laf themeId="Islands Light"/></component></application>')
                    (config / "options/colors.scheme.xml").write_text(
                        '<application><component name="EditorColorsManagerImpl"><global_color_scheme name="Islands Light"/></component></application>')
                process = launch(project, log)
                wait_for(project_window, 150, "Project did not reopen")
                xdo("key", reading_audit.FOCUS_OPEN)
            record["language"] = language_ui.verify(
                sdk, project, run, env, xdo, screen, wait_for, restart, first_archive, archive,
                check_picker=scenario == "review-picker" or (scenario == "language-upgrade" and plugin_version(first_archive) in ("0.1.60", "0.1.61")))
            record["entry"] = "Find Action > Open CodePerch Analysis"
            record["observed"] = record["language"]["firstUse"]
        if scenario in ("method-calls", "watch-window"):
            import measurement_resources
            record["resources"] = measurement_resources.pair_limits(sdk, run, process)
        if scenario == "reconnect-experiment":
            record["reconnectExperiment"] = reconnect_experiment_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            reconnect_experiment_test.reopen(project, run, xdo, wait_for, record["reconnectExperiment"])
        if scenario in ("linked-window", "coverage-window", "coverage-window-duplicate"):
            record["resources"] = measurement_resources.pair_limits(sdk, run, process)
            record["linkedWindow"] = linked_window_test.verify(project, run, xdo, screen, wait_for, at_launch)
            if scenario.startswith("coverage-window"):
                record["coverage"] = coverage_agent_test.verify(project, run, coverage_session, record["linkedWindow"])
            assert record["resources"] == measurement_resources.pair_limits(sdk, run, process)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            linked_window_test.reopen(run, xdo, wait_for, record["linkedWindow"])
            record["reopenedResources"] = measurement_resources.pair_limits(sdk, run, process)
        if scenario == "method-calls":
            record["methodCalls"] = method_calls_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            method_calls_test.reopen(run, xdo, wait_for, record["methodCalls"])
        if scenario == "watch-window":
            record["watchWindow"] = watch_window_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            watch_window_test.without_agent(project)
            process = launch(project, log)
            open_window("CodePerch")
            watch_window_test.reopen(project, run, xdo, wait_for, record["watchWindow"])
        if scenario in ("method-calls", "watch-window"):
            record["reopenedResources"] = measurement_resources.pair_limits(sdk, run, process)
        if scenario == "paused-experiment":
            record["pausedExperiment"] = paused_experiment_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            paused_experiment_test.reopen(project, run, xdo, wait_for, record["pausedExperiment"])
        if scenario == "route-experiment":
            record["routeExperiments"] = route_experiment_test.verify(sdk, project, run, env, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            route_experiment_test.reopen(project, run, xdo, wait_for, record["routeExperiments"])
        if scenario == "manual-experiment":
            record["manualExperiments"] = manual_experiment_test.verify(sdk, project, run, env, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            manual_experiment_test.reopen(project, run, xdo, wait_for, record["manualExperiments"])
        if scenario == "test-run-results":
            record["junitRunResults"] = native_junit_results.verify(sdk, project, run, env, xdo, screen, wait_for, junit_fixture)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            native_junit_results.reopen(project, run, xdo, wait_for, record["junitRunResults"])
        if scenario == "test-caller":
            record["nativeTestCaller"] = native_test_caller.verify(sdk, project, run, env, xdo, screen, wait_for, junit_fixture)
            assert not list((run / "config/codeperch-analysis/projects").glob("*/runs/*.json"))
        if scenario == "branch-recording":
            record["branchPoints"] = branch_recording_test.verify(run, xdo, screen, wait_for, branch_points)
        if scenario == "async-timing":
            record["asyncTiming"] = async_timing_test.verify(run, xdo, screen, wait_for, async_samples)
        if scenario == "async-links":
            record["asyncLinks"] = async_links_test.verify(run, xdo, screen, wait_for, async_facts)
        if scenario == "method-recording":
            record["methodRecordings"] = method_recording_test.verify(run, xdo, screen, wait_for, method_facts)
            stop_ide(process)
            legacy = method_recording_test.prepare_legacy(run, method_facts)
            process = launch(project, log)
            open_window("CodePerch")
            record["legacyProjection"] = method_recording_test.reopen(run, xdo, screen, wait_for, method_facts, legacy)
        if scenario in {"pooled-recording", "pooled-unsupported"}:
            record["pooledTransactions"] = pooled_recording_test.verify(run, xdo, screen, wait_for, pooled_truth, scenario == "pooled-unsupported")
        if scenario == "replica-recording":
            record["standby"] = replica_recording_test.verify(run, xdo, screen, wait_for, replica_facts)
        if scenario == "boundary-recording":
            record["boundaries"] = boundary_recording_test.verify(run, xdo, screen, wait_for, boundary_facts)
        if scenario == "transaction-recording":
            record["transactions"] = transaction_recording_test.verify(run, xdo, screen, wait_for, tx_facts)
            stop_ide(process)
            transaction_recording_test.remove_inputs(run)
            process = launch(project, log)
            open_window("CodePerch")
            record["reopened"] = transaction_recording_test.reopen(run, xdo, wait_for, tx_facts)
        if scenario in {"fixture-database", "database-unavailable"}:
            record["database"] = database_test.verify(order_database, run, xdo, screen, wait_for, scenario == "database-unavailable")
        if scenario == "selection-performance":
            record["performance"] = selection_performance_test.verify(sdk, project, run, env, xdo, screen, wait_for,process)
        if scenario == "probe-hotswap":
            record["probeHotSwap"] = probe_hotswap_test.verify(project, run, xdo, screen, wait_for, probe_hashes)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            probe_hotswap_test.reopen(run, xdo, wait_for, record["probeHotSwap"])
        if reply_audit:
            import reply_audit_test as replies
            import presentation_test
            record["replyReading"] = replies.review(sdk, project, run, env, xdo, screen, wait_for, scenario)
            variants = [("zh-CN","light")]
            if scenario == "focus-audit":
                variants += [("en","light"), ("zh-CN","dark"), ("en","dark")]
                record["focusRounds"] = []
                (run / "focus-progress.json").write_text(json.dumps(record, ensure_ascii=False))
            for locale, theme in variants:
                stop_ide(process)
                presentation_test.configure(config, locale, theme)
                process = launch(project, log)
                wait_for(project_window, 150, "Reopened fixture window missing")
                facts = record["replyReading"] if scenario != "focus-audit" else {"screens": []}
                prefix = f"{locale}-{theme}-" if scenario == "focus-audit" else ""
                replies.reopen(project, run, xdo, screen, wait_for, facts, scenario, locale, theme, prefix)
                if scenario == "focus-audit":
                    record["focusRounds"].append(facts)
                    (run / "focus-progress.json").write_text(json.dumps(record, ensure_ascii=False))
        if scenario == "reading-audit":
            import measurement_resources, presentation_test
            record["resources"] = measurement_resources.pair_limits(sdk, run, process)
            selected, digest = reading_audit.select_and_ask(sdk, project, run, env, xdo, screen, wait_for)
            wide = reading_audit.read_layout(run, xdo, wait_for)
            stop_ide(process)
            presentation_test.configure(config, "zh-CN", "light")
            process = launch(project, log)
            wait_for(project_window, 150, "Localized fixture project did not reopen")
            narrow = reading_audit.read_layout(run, xdo, wait_for, narrow=True)
            record["reopenedResources"] = measurement_resources.pair_limits(sdk, run, process)
            record["readingAudit"] = {"question": reading_audit.QUESTION, "selectedJava": reading_audit.CODE,
                                      "fromLine": 4, "toLine": 9, "sourceSha256": digest,
                                      "reopenedLocale": "zh-CN", "reopenedTheme": "light",
                                      "keyboardCopyAndNavigation": ["en/dark", "zh-CN/light"],
                                      "screens": [selected, *wide, *narrow]}
        if scenario in {"citation-details", "cited-presentation"}:
            record["citations"] = citation_test.verify(sdk, project, run, env, xdo, screen, wait_for)
        if scenario == "cited-presentation":
            record["narrow"] = citation_test.narrow_preview(run, xdo, screen, wait_for)
            record["appearances"] = []
            for lang, theme in (("en", "dark"), ("en", "light"), ("zh-CN", "light"), ("zh-CN", "dark")):
                stop_ide(process)
                presentation = citation_test.presentation_test
                presentation.configure(config, lang, theme)
                process = launch(project, log)
                wait_for(project_window, 150, "Populated project window missing")
                record["appearances"].append(citation_test.appearance(run, xdo, screen, wait_for, lang, theme, record["citations"]))
        if scenario == "presentation":
            record["presentation"] = []
            for lang, theme in (("en", "dark"), ("en", "light"), ("zh-CN", "light"), ("zh-CN", "dark")):
                if record["presentation"]:
                    stop_ide(process)
                    presentation_test.configure(config, lang, theme)
                    process = launch(project, log)
                    wait_for(project_window, 150, "Project window missing after appearance change")
                record["presentation"].append(presentation_test.verify(run, xdo, wait_for, lang, theme))
        if scenario == "disk":
            import platform
            record["install"] = {"entry": "Settings > Plugins > Install Plugin from Disk",
                                 "filename": archive.name, "bytes": archive.stat().st_size,
                                 "system": platform.freedesktop_os_release()["PRETTY_NAME"],
                                 "architecture": platform.machine(), "initialUserPlugins": [], "selectedCopy": "Perch.zip",
                                 "disabledPlugin": "com.intellij.mcpServer"}
        if scenario == "no-mcp":
            record["disabledPlugin"] = "com.intellij.mcpServer"
        if scenario == "routing":
            import routing_test
            record["routing"] = routing_test.verify(sdk, project, run, env, xdo, screen, wait_for, port)
        if scenario == "mcp":
            record["mcp"] = mcp_test.verify(sdk, project, run, env, xdo, screen, wait_for, port, panel_visible)
            if "created" in record["mcp"]:
                from selection_test import verify_navigation
                stop_ide(process)
                process = launch(project, log)
                open_window("Return to original lines")
                verify_navigation(run, xdo, wait_for)
                client = mcp_test.Client(port)
                client.initialize()
                assert mcp_test.payload(client.call("codeperch_analysis_context", {"projectPath": str(project)})) == {"error": "STALE_SELECTION"}
                assert mcp_test.payload(client.call("codeperch_analysis_requests", {"projectPath": str(project)})) == {"items": []}
                current = next((config / "codeperch-analysis/projects").glob("*/analyses/*/current"))
                after = json.loads(current.read_text())["requests"][0]
                assert after["requestId"] == record["mcp"]["queue"]["replacement"] and after["state"] == "APPLIED"
                assert after["applied"]["receiptId"] == record["mcp"]["reply"]["receipt"]["receiptId"]
                record["mcp"]["reply"]["committedReplyRecovered"] = True
                record["mcp"]["restart"] = ["question restored", "original lines copied", "grant expired"]
        if scenario == "host":
            import host_test
            from selection_test import verify_navigation, committed_review
            record["host"] = host_test.verify(sdk, project, run, env, xdo, screen, wait_for, port, panel_visible)
            stop_ide(process)
            (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\n")
            process = launch(project, log)
            open_window("Return to original lines")
            verify_navigation(run, xdo, wait_for)
            current = next((config / "codeperch-analysis/projects").glob("*/analyses/*/current"))
            assert committed_review(current)["findings"][-1]["id"] == record["host"]["findingId"]
            assert json.loads(current.read_text())["requests"][0]["applied"]["receiptId"] == record["host"]["receiptId"]
            record["host"]["offlineRestart"] = ["MCP disabled", "original lines copied", "same finding and receipt"]
        if scenario == "relations":
            record["disabledPlugin"] = "com.intellij.mcpServer"
            record["relations"] = relations_test.verify(sdk, project, run, env, xdo, screen, wait_for)
        if scenario in {"git-history", "git-rename", "git-delete", "merge-first", "merge-second", "merge-parents"}:
            record["gitHistory"] = history_test.verify(run, xdo, screen, wait_for, history, scenario)
        if scenario == "method":
            record["disabledPlugin"] = "com.intellij.mcpServer"
            record["method"] = method_test.verify(sdk, project, run, env, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("Return to original lines")
            method_test.verify_reopened(run, xdo, wait_for)
            record["method"]["reopenedExactOverload"] = True
        if scenario in ("branch-pair", "revision-interval"):
            record["interval"] = interval_test.verify(run, xdo, screen, wait_for, refs, scenario)
        if scenario in ("selection-index", "selection-index-drift"):
            record["indexSelection"] = index_selection_test.verify(sdk, project, run, env, xdo, screen, wait_for,
                                                                    scenario == "selection-index-drift")
        if scenario == "document":
            record["document"] = document_test.capture(sdk, project, run, env, xdo, screen, wait_for)
            stop_ide(process)
            source = project / "src/main/java/demo/ReceiptPolicy.java"
            source.write_text(source.read_text().replace("== 7", "> 99").replace("== 1", "> 99"))
            process = launch(project, log)
            open_window("Return to original lines")
            document_test.reopen(project, run, xdo, screen, wait_for)
            record["document"]["reopenedReadOnly"] = True
        if scenario == "frame-reconnect":
            record["reconnect"] = reconnect_frame_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            reconnect_frame_test.reopen(run, xdo, screen, wait_for, record["reconnect"])
        if scenario == "frame-hotswap":
            record["hotSwap"] = hotswap_frame_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            hotswap_frame_test.reopen(run, xdo, screen, wait_for, record["hotSwap"])
        if scenario in frame_scenarios:
            record["frame"] = frame_test.verify(project, run, xdo, screen, wait_for, frame_policy, frame_menu=scenario in ("frame-menu", "frame-overload"), long_overload=scenario == "frame-overload", switch_loader=scenario == "frame-loaders", debug_info=debug_info)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            frame_test.reopen(run, xdo, screen, wait_for, record["frame"])
            record["frame"]["historicalAfterRestart"] = True
        if scenario == "update-to-database":
            from selection_test import capture_question, open_tool_tab
            current = capture_question(sdk, project, run, env, xdo, screen, wait_for, "Which orders should be checked independently?")
            source = provenance_test.verify(fixture_recordings, run, xdo, screen, wait_for, current, project)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            open_tool_tab(run, xdo, wait_for, "Source review")
            record["linkedDatabase"] = database_test.linked(run, order_database, xdo, screen, wait_for, source, current)
        if scenario == "trace-site":
            record["traceSite"] = trace_site_test.verify(project, fixture_recordings, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            trace_site_test.reopen(project, fixture_recordings, run, xdo, screen, wait_for, record["traceSite"])
        if scenario in ("runtime-review", "runtime-site"):
            from selection_test import capture_question, click_text, click_command
            current = capture_question(sdk, project, run, env, xdo, screen, wait_for, "Why did the receipt path change?")
            record["provenance"] = provenance_test.verify(fixture_recordings, run, xdo, screen, wait_for, current)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            if not click_text(run, xdo, "Source review"):
                xdo("mousemove", "1310", "72", "click", "1")
                wait_for(lambda: click_text(run, xdo, "Source review"), 35, "Source review tab missing")
            wait_for(lambda: click_command(run, xdo, "Inspect runtime evidence"), 40, "Pinned runtime evidence missing")
            wait_for(lambda: "spanid" in screen().lower(), 35, "Private span details missing")
            evidence = record["provenance"]["pinned"]["privateBasis"]
            def inspected():
                from recording_test import copied
                text = copied(xdo, 1000, 396)
                return all(evidence[key]["spanId"] in text and evidence[key]["runId"] in text for key in ("left", "right"))
            wait_for(inspected, 35, "The reopened evidence did not identify both original spans")
            record["pinnedAfterRestart"] = True
            if scenario == "runtime-site":
                from selection_test import click_command
                from library_follow_test import selection
                wait_for(lambda: click_text(run, xdo, "Open A fixture call site"), 30, "Fixture site not offered")
                wait_for(lambda: "ordertelemetry" in screen().lower() and "open a fixture" not in screen().lower(),
                         35, "Fixture source did not open")
                # 固定深色沙箱：按实际选区的蓝色行带恢复编辑器焦点，再复制这行。
                from PIL import Image
                def highlighted_row():
                    image = run / "fixture-site.png"
                    subprocess.run(["import", "-window", "root", str(image)], check=True)
                    with Image.open(image) as shot:
                        rgb = shot.convert("RGB")
                        rows = [y for y in range(120, 800)
                                if sum(rgb.getpixel((x, y)) == (33, 66, 131) for x in range(600, 810, 15)) >= 6]
                    if 15 <= len(rows) <= 28 and rows[-1] - rows[0] + 1 == len(rows):
                        return rows[len(rows) // 2]
                wait_for(highlighted_row, 35, "Observed call site was not selected")
                y = highlighted_row()
                xdo("mousemove", "740", str(y), "click", "1", "key", "Home", "shift+End")
                original = selection(xdo).strip()
                assert 'step("markPaid"' in original and len(original.splitlines()) == 1, original
                file = project / "src/main/java/demo/OrderTelemetry.java"
                body = file.read_bytes()
                lines = body.decode().splitlines()
                assert sum(line.strip() == original for line in lines) == 1
                line_number = next(i for i, line in enumerate(lines, 1) if line.strip() == original)
                record["observedCallSite"] = {"file": "src/main/java/demo/OrderTelemetry.java", "line":line_number,
                        "operation":"markPaid", "sourceSha256":hashlib.sha256(body).hexdigest(), "copiedLine":original}
                stop_ide(process)
                file.write_bytes(b"// changed fixture after capture\n" + body)
                process = launch(project, log)
                open_window("CodePerch")
                if not click_text(run, xdo, "Source review"):
                    xdo("mousemove", "1310", "72", "click", "1")
                    wait_for(lambda: click_text(run, xdo, "Source review"), 35, "Source review tab missing")
                wait_for(lambda: click_command(run, xdo, "Inspect runtime evidence"), 35, "Observation missing")
                wait_for(inspected, 35, "Changed-source check did not reopen the original evidence")
                # 三个按钮从左至右为 A、B、关闭，先确认两侧运行身份再按 B。
                if not click_text(run, xdo, "Open B fixture call site"):
                    xdo("mousemove", "1158", "596", "click", "1")
                wait_for(lambda: "SOURCE_DRIFT" in screen().upper(), 35, "Changed source was accepted")
                record["changedSite"] = "SOURCE_DRIFT"
        if scenario == "receipt-replay":
            older = receipt_replay_test.launch(run, replay_root, xdo, screen, wait_for, 1)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            newer = receipt_replay_test.launch(run, replay_root, xdo, screen, wait_for, 2)
            record["receiptReplay"] = receipt_replay_test.inspect(run, replay_root, xdo, screen, wait_for, older, newer)
        if scenario == "comparison-sites":
            from selection_test import capture_question
            import comparison_sites_test
            current = capture_question(sdk, project, run, env, xdo, screen, wait_for, "Where do completed and rolled-back attempts diverge?")
            traced = recording_coverage_test.verify(fixture_recordings, external_recordings, run, xdo, screen, wait_for, current)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            record["comparisonSites"] = comparison_sites_test.reopen(project, run, xdo, screen, wait_for, traced["comparisonSites"])
        if scenario == "recording-coverage":
            record["sourceCoverage"] = recording_coverage_test.verify(fixture_recordings, external_recordings, run, xdo, screen, wait_for)
        if scenario == "provenance":
            record["provenance"] = provenance_test.verify(fixture_recordings, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("Recordings")
            provenance_test.reopen(run, xdo, wait_for, record["provenance"])
            record["verifiedAfterRestart"] = True
        if scenario == "missing-batch":
            record["coverage"] = recording_test.verify_missing_batch(recording_inputs, run, xdo, screen, wait_for)
        if scenario == "missing-counts":
            record["withoutCounts"] = recording_test.verify(recording_inputs, run, xdo, screen, wait_for, include_rows=False)
            record["comparison"] = "OBSERVED_PATH"
        if scenario == "recordings":
            record["recordings"] = recording_test.verify(recording_inputs, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("Recordings")
            recording_test.reopen(run, xdo, screen, wait_for)
            record["independentImportsAfterRestart"] = True
        if scenario == "local-run":
            record["localRuns"] = local_run_test.verify(project, run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("CodePerch")
            local_run_test.reopen(project, run, xdo, screen, wait_for, record["localRuns"])
            record["localRuns"]["historyAfterRestart"] = True
        if scenario == "library-recovery":
            record["linked"] = library_follow_test.capture(sdk, project, run, env, xdo, screen, wait_for, baseline)
            for layout, change in (("sibling", library_follow_test.detach_sources), ("gradle", library_follow_test.move_to_gradle_layout)):
                stop_ide(process)
                source_archive = change(project)
                process = launch(project, log)
                open_window("Return to original lines")
                library_follow_test.reopened(run, xdo, screen, wait_for)
                record[layout] = {"archiveSha256": hashlib.sha256(source_archive.read_bytes()).hexdigest(), "copiedOriginalLine": True}
            stop_ide(process)
            shutil.copyfile(project / "client2/libs/receipt-policy-2.0-sources.jar", source_archive)
            process = launch(project, log)
            open_window("Return to original lines")
            library_follow_test.verify_changed_jar(run, xdo, screen, wait_for)
            record["changedFallback"] = "SOURCE_DRIFT"
        if scenario == "reviewed-calls":
            record["linked"] = library_follow_test.capture(sdk, project, run, env, xdo, screen, wait_for, baseline, True)
            record["assessment"] = library_follow_test.assess_saved_call(run, xdo, screen, wait_for)
        if scenario in ("shared-library", "shared-rebind"):
            record["linked"] = library_follow_test.capture(sdk, project, run, env, xdo, screen, wait_for, baseline, shared_module="client2")
            stop_ide(process)
            shared_library_test.move_jar(project)
            process = launch(project, log)
            open_window("Return to original lines")
            shared_library_test.check_reopened(run, xdo, screen, wait_for)
            record["reopenedAfterRelocation"] = True
            if scenario == "shared-rebind":
                record["publicExport"] = shared_library_test.export_review(run, xdo, screen, wait_for)
                stop_ide(process)
                rebound = shared_library_test.copy_checkout(project, run)
                process = launch(rebound, log)
                open_window(empty_label)
                record["rebound"] = shared_library_test.import_review(run, xdo, screen, wait_for)
        if scenario == "library-follow":
            record["linked"] = library_follow_test.capture(sdk, project, run, env, xdo, screen, wait_for, baseline)
            stop_ide(process)
            process = launch(project, log)
            open_window("Return to original lines")
            library_follow_test.reopened(run, xdo, screen, wait_for)
            record["linked"]["reopenedLibrarySelection"] = True
            record["linked"]["markdownSha256"] = library_follow_test.export_markdown(run, xdo, screen, wait_for)
            stop_ide(process)
            # IDE 关闭后，将同一坐标的附源码替换为错误版本，排除路径或模块名碰巧相同。
            shutil.copyfile(project / "client2/libs/receipt-policy-2.0-sources.jar",
                            project / "client1/libs/receipt-policy-1.0-sources.jar")
            process = launch(project, log)
            open_window("Return to original lines")
            library_follow_test.verify_changed_jar(run, xdo, screen, wait_for)
            record["linked"]["changedJar"] = "SOURCE_DRIFT"
        if scenario in ("binary", "binary-symbols"):
            record["binaries"] = binary_test.verify(sdk, project, run, env, xdo, screen, wait_for, scenario == "binary-symbols")
        if scenario == "multi-release":
            record["multiRelease"] = archive_evidence
            record["sourcePerModule"] = mr_test.verify(sdk, project, run, env, xdo, screen, wait_for)
        if scenario == "java":
            record["javaSources"] = java_test.verify(sdk, project, run, env, xdo, screen, wait_for)
        if scenario == "diff-unsaved":
            record["unsavedDiff"] = diff_test.unsaved(project, run, xdo, screen, wait_for)
        if scenario in ("diff", "diff-left", "diff-index", "diff-multiroot"):
            left = scenario in ("diff-left", "diff-multiroot")
            record["nativeDiff"] = diff_test.verify(sdk, project, run, env, xdo, screen, wait_for, baseline,
                    expected_line="return affectedRows >= 0;" if left else "return affectedRows == 1;",
                    side="LEFT" if left else "RIGHT", nested=left, staged=scenario == "diff-index", exact_line=scenario == "diff-multiroot")
            if scenario == "diff-multiroot":
                from selection_test import click_command
                anchor = record["nativeDiff"]
                peer = project / "another-root"
                peer_commit = subprocess.check_output(["git", "-C", peer, "rev-parse", "HEAD"], text=True).strip()
                assert peer_commit != anchor["diff"]["left"]["commit"] == baseline
                inner = "main/java/demo/ReceiptPolicy.java"
                assert "== 777" in subprocess.check_output(["git", "-C", peer, "show", "HEAD:" + inner], text=True)
                stop_ide(process)
                version = next((run / "config/codeperch-analysis/projects").glob("*/versions/" + anchor["sha256"]))
                version.unlink()
                process = launch(project, log)
                open_window("Return to original lines")
                wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Saved source action missing")
                wait_for(lambda: "MISSING_DIFF_VERSION" in screen().upper(), 35, "Missing version was not reported")
                record["multiRoot"] = {"repositoryRelativePath":inner, "peerCommit":peer_commit,
                                       "selectedCommit":baseline, "reopenedCaretLine":5, "missingPrivateCopy":"MISSING_DIFF_VERSION"}
        if scenario in ("review", "branch", "no-mcp"):
            from selection_test import verify_selection, verify_navigation, verify_import, verify_branch
            verify_selection(sdk, project, run, env, xdo, screen, wait_for)
            if scenario == "branch":
                record["branchReview"] = verify_branch(run, xdo, screen, wait_for)
            stop_ide(process)
            process = launch(project, log)
            open_window("Return to original lines")
            verify_navigation(run, xdo, wait_for)
            stop_ide(process)
            rebound = run / "order-review-rebound"
            shutil.copytree(project / "src", rebound / "src")
            process = launch(rebound, log)
            open_window(empty_label)
            verify_import(run, xdo, screen, wait_for)
            verify_navigation(run, xdo, wait_for)
            record["review"] = ["capture", "pin", "redacted-export", "restart", "original-range", "rebound-import", "imported-range"]
        (run / "result.json").write_text(json.dumps(record, indent=2))
        print(json.dumps(record), run)
        if scenario == "selection-performance":
            measured = record["performance"]
            if measured["referenceLimitsMatch"] and not measured["metStaticBudget"]:
                raise AssertionError(f"Reference runner exceeded the static latency budget: {run / 'result.json'}")
    except Exception:
        if language_test and process.poll() is None:
            subprocess.run(["import","-window","root",str(run / "language-failure.png")], check=False)
        raise
    finally:
        stop_ide(process)
