"""在独立沙箱内检查 Database Tools 对自建 SQLite 数据源的真实入口。"""
import os
import sqlite3
import subprocess
from uuid import uuid4
from xml.etree import ElementTree as ET

import time
from pathlib import Path

import presentation_test
from selection_test import click_text, open_tool_tab
from library_follow_test import selection


def prepare(project, config, disabled=False, launch_in_ide=False):
    presentation_test.keymap(config)
    keymap = config / "keymaps/CodePerchView.xml"
    model = ET.parse(keymap)
    for action_id, shortcut in (("ActivateDatabaseToolWindow", "control alt shift F7"),
                                ("CloseAllNotifications", "control alt shift F9")):
        action = ET.SubElement(model.getroot(), "action", id=action_id)
        ET.SubElement(action, "keyboard-shortcut", {"first-keystroke": shortcut})
    model.write(keymap, encoding="utf-8")
    if disabled:
        (config / "disabled_plugins.txt").write_text("com.intellij.database\ncom.intellij.mcpServer\n")
        return None
    output = project / "build/codeperch-fixture"
    database = output / "orders.sqlite"
    if not launch_in_ide:
        subprocess.run(["java", "-cp", os.environ["CODEPERCH_TELEMETRY_CP"], "demo.OrderTelemetry", str(output)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
        assert database.is_file()
        with sqlite3.connect(database.as_uri() + "?mode=ro", uri=True) as con:
            assert con.execute("select tenant,id,state from orders order by tenant,id").fetchall() == [
                ("other", 1001, "PENDING"), ("training", 1001, "PAID"), ("training", 1002, "PENDING")]
        with sqlite3.connect(database) as writable:
            writable.execute("alter table orders add column private_note text default 'PRIVATE_ROW_FIXTURE_CANARY'")
    uri = database.as_uri() + "?mode=ro"
    root = ET.Element("project", version="4")
    sources = ET.SubElement(root, "component", name="DataSourceManagerImpl", format="xml",
                            attrib={"multifile-model": "true"})
    source = ET.SubElement(sources, "data-source", source="LOCAL", name="CodePerch training", uuid=str(uuid4()))
    for k, v in (("driver-ref", "sqlite.xerial"), ("synchronize", "false"), ("read-only", "true"),
                 ("jdbc-driver", "org.sqlite.JDBC"), ("jdbc-url", "jdbc:sqlite:" + uri),
                 ("working-dir", "$ProjectFileDir$")):
        ET.SubElement(source, k).text = v
    (project / ".idea").mkdir(exist_ok=True)
    ET.ElementTree(root).write(project / ".idea/dataSources.xml", encoding="utf-8", xml_declaration=True)
    return database


def verify(database, run, xdo, screen, wait_for, disabled=False):
    open_tool_tab(run, xdo, wait_for, "Test database")
    def displayed():
        xdo("mousemove", "1090", "250", "click", "1", "key", "ctrl+a")
        return selection(xdo)
    if disabled:
        wait_for(lambda: "Database Tools is unavailable" in displayed(), 30, "Missing Tools state not visible")
        return {"databaseToolsEnabled":False, "display":"Database Tools is unavailable"}

    wait_for(lambda: click_text(run, xdo, "Bind order fixture"), 35, "Binding action missing")
    wait_for(lambda: "300" in screen() and "training" in screen().lower(), 30, "Scoped binding confirmation missing")
    xdo("key", "Return")
    wait_for(lambda: "Enter an order ID" in displayed(), 30, "Binding not accepted")

    def lookup(expected):
        wait_for(lambda: click_text(run, xdo, "Look up order state"), 30, "Lookup action missing")
        wait_for(lambda: expected in displayed(), 30, "Lookup result missing: " + expected)
        value = displayed()
        assert "PRIVATE_ROW_FIXTURE_CANARY" not in value and str(run) not in value
        return value
    def order(number):
        wait_for(lambda: click_text(run, xdo, "Training order ID",offset_x=240), 20, "Order ID missing")
        xdo("key","ctrl+a")
        xdo("type",str(number))
        xdo("key","Return")

    a = lookup("State PAID")
    assert "Tenant training" in a and "order 1001" in a
    order(1002)
    c = lookup("State PENDING")
    assert "order 1002" in c
    order(1003)
    missing = lookup("No matching row")
    assert "order 1003" in missing
    with sqlite3.connect(database) as locked:
        locked.execute("BEGIN EXCLUSIVE")
        timeout = lookup("timed out")
        locked.rollback()
    mode = database.stat().st_mode & 0o777
    try:
        database.chmod(0)
        denied = lookup("connection was denied")
    finally:
        database.chmod(mode)
    order(1001)
    restored = lookup("State PAID")
    wait_for(lambda: click_text(run, xdo, "Display column",offset_x=200), 20, "Allowed columns missing")
    xdo("key", "--delay", "180", "End", "Return")
    identity = lookup("Column id")
    assert "1001" in identity and "PAID" not in identity

    assert "Private" not in restored
    xdo("key","Right")
    screen()
    (run / "fixture-order-row.png").write_bytes((run / "window.png").read_bytes())

    wait_for(lambda: click_text(run, xdo, "Open bound data source in Database"), 25, "Database navigation missing")
    def native_selected():
        screen()
        crop = run / "database-tree-region.png"
        subprocess.run(["convert", str(run / "window.png"), "-crop", "460x290+928+55", "+repage", "-resize", "155%", str(crop)], check=True)
        shown = subprocess.check_output(["tesseract", str(crop), "stdout", "--psm", "6"], text=True, stderr=subprocess.DEVNULL).lower()
        if "database import" in shown or "got it" in shown:
            xdo("mousemove", "1008", "224", "click", "1")
            return False
        # 选中行采用系统强调色，单独读取表头与树节点，避免蓝底上的细字被 OCR 忽略。
        top = run / "database-selected-source.png"
        subprocess.run(["convert", str(run / "window.png"), "-crop", "430x120+929+52", "+repage",
                        "-resize", "300%", "-colorspace", "Gray", "-negate", "-auto-level", str(top)], check=True)
        node = subprocess.check_output(["tesseract", str(top), "stdout", "--psm", "11"], text=True, stderr=subprocess.DEVNULL).lower()
        return "database" in node and "codeperch training" in node
    wait_for(native_selected, 40, "Native Database source was not selected")
    (run / "native-fixture-source.png").write_bytes((run / "window.png").read_bytes())
    for root in (run / "log", run / "config/codeperch-analysis"):
        for out in root.rglob("*"):
            if out.is_file() and out.stat().st_size <= 8*1024*1024:
                assert b"PRIVATE_ROW_FIXTURE_CANARY" not in out.read_bytes()
    return {"databaseToolsEnabled":True, "nativeView":"Database > CodePerch training", "fixture":"SQLite",
            "first":a,"rollback":c,"missing":missing,"timeout":timeout,"permission":denied,
            "restored":restored,"idProjection":identity,"sensitiveColumnOutsideLogsAndPanel":True}

def linked(run, database, xdo, screen, wait_for, verified, pointer):
    from selection_test import click_command, committed_review
    original = committed_review(pointer)
    observed = verified["pinned"]["observed"]
    basis = verified["pinned"]["privateBasis"]
    assert observed["comparison"]["kind"] == "OBSERVED_ROW_COUNT"
    wait_for(lambda: click_command(run, xdo, "Inspect runtime evidence"), 35, "Verified observation missing")
    wait_for(lambda: "fixture-reported call site" in screen().lower() or "spanid" in screen().lower(),
             35, "Rechecked recording references missing")
    # 默认焦点是关闭；上一个按钮从本次证据打开独立观察。
    xdo("key", "--delay", "180", "shift+Tab", "space")
    def displayed():
        xdo("mousemove", "1090", "250", "click", "1", "key", "ctrl+a")
        return selection(xdo)
    def scoped():
        view = displayed()
        return all(t in view for t in (observed["id"], basis["left"]["traceId"], basis["right"]["traceId"], "no order key"))
    wait_for(scoped, 25, "Source identities or explicit manual lookup missing")
    wait_for(lambda: click_text(run, xdo, "Bind order fixture"), 25, "Binding action absent")
    wait_for(lambda: "lock wait" in screen().lower(), 25, "Read-only scope missing")
    xdo("key","Return")
    wait_for(lambda: "Enter an order ID" in displayed(), 25, "Source did not bind")
    wait_for(lambda: click_text(run, xdo, "Look up order state"), 20, "Lookup control absent")
    wait_for(lambda: "Choose a positive order ID" in displayed(), 25, "An order key was guessed")
    wait_for(lambda: click_text(run, xdo, "Training order ID", offset_x=240), 25, "Manual key field missing")
    xdo("key", "ctrl+a")
    xdo("type","1002")
    wait_for(lambda: click_text(run, xdo, "Look up order state"), 25, "Lookup control missing")
    def complete():
        view = displayed()
        return all(t in view for t in ("State PENDING", "order 1002", "Independent read at",
                                       observed["id"], basis["left"]["traceId"], basis["right"]["traceId"]))
    wait_for(complete, 30, "Independent observation did not preserve original basis")
    with sqlite3.connect(database.as_uri() + "?mode=ro", uri=True) as fresh:
        assert fresh.execute("select state from orders where tenant=? and id=?", ("training", 1002)).fetchone() == ("PENDING",)
    assert committed_review(pointer) == original
    xdo("key", "Right")
    screen()
    (run/"application-and-row.png").write_bytes((run/"window.png").read_bytes())
    return {"sourceEvidence":observed["id"],"reviewRevision":original["revision"],"leftRows":observed["comparison"]["leftRows"],
            "rightRows":observed["comparison"]["rightRows"],"leftTrace":basis["left"]["traceId"],"rightTrace":basis["right"]["traceId"],
            "emptyKeyRejected":True,"selectedOrder":1002,"observerState":"PENDING","revisionAfterRead":original["revision"]}
