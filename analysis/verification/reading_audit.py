"""在真实 IDEA 检查长中文问题、保留缩进的 Java 选区和窄工具窗口。"""
import hashlib
import subprocess
import time
from xml.etree import ElementTree as ET

from citation_test import clipboard, prepare as prepare_keys
from library_follow_test import selection
from selection_test import committed_review

QUESTION = ('同一个订单在重试时会多次经过这段判断。请沿着更新行数为零、一和二的三条路径逐行说明，'
            '什么时候生成支付回执，什么时候直接返回？如果事务稍后回滚，当前源码能证明什么，'
            '还需要哪条运行记录才能确认最终结果？请保留各层缩进和原始行号，方便下一位审查人回到同一段逻辑。'
            ' When a retry reaches this branch, which observation distinguishes an accepted receipt '
            'from a transaction that later rolls back? Keep the original indentation and line range.')
CODE = '''    public static boolean shouldRecord(int affectedRows) {
        if (affectedRows == 1) {
            return true;
        }
        return false;
    }'''


def prepare(project, config):
    prepare_keys(config)
    path = config / 'keymaps/CodePerchView.xml'
    tree = ET.parse(path)
    action = ET.SubElement(tree.getroot(), 'action', id='CodePerch.Analysis.Selection')
    ET.SubElement(action, 'keyboard-shortcut', {'first-keystroke': 'control alt shift F6'})
    tree.write(path, encoding='utf-8')
    source = project / 'src/main/java/demo/ReceiptPolicy.java'
    source.write_text('package demo;\n\npublic final class ReceiptPolicy {\n' + CODE + '\n}\n')


def frame(xdo):
    window = xdo('search', '--onlyvisible', '--name', 'order-review').splitlines()[-1]
    geometry = dict(line.split('=', 1) for line in xdo('getwindowgeometry', '--shell', window).splitlines())
    return window, {key: int(geometry[key]) for key in ('X', 'Y', 'WIDTH', 'HEIGHT')}


def capture(run, xdo, name):
    window, size = frame(xdo)
    file = run / (name + '.png')
    subprocess.run(['import', '-window', window, str(file)], check=True)
    actual = subprocess.check_output(['identify', '-format', '%w %h', file], text=True)
    assert actual == f"{size['WIDTH']} {size['HEIGHT']}"
    return {'file': file.name, 'sha256': hashlib.sha256(file.read_bytes()).hexdigest(),
            'width': size['WIDTH'], 'height': size['HEIGHT']}


def paste_question(xdo):
    # 独立 Xvfb 剪贴板保留完整 Unicode，由真实的 IDEA 输入框处理粘贴。
    import tkinter as tk
    root = tk.Tk()
    root.withdraw()
    try:
        root.clipboard_clear()
        root.clipboard_append(QUESTION)
        root.update()
        xdo('key', 'ctrl+v')
        until = time.monotonic() + 1
        while time.monotonic() < until:
            root.update()
            time.sleep(.025)
    finally:
        root.destroy()


def select_and_ask(sdk, project, run, env, xdo, screen, wait_for):
    source = project / 'src/main/java/demo/ReceiptPolicy.java'
    subprocess.run([sdk / 'bin/idea', '--line', '4', str(source)], env=env, capture_output=True, check=True, timeout=45)
    wait_for(lambda: 'ReceiptPolicy' in screen(), 40, 'Source editor missing')
    def selected():
        xdo('mousemove', '700', '165', 'click', '1')
        xdo('key', '--delay', '75', 'ctrl+shift+KP_Add', 'ctrl+Home', 'Down', 'Down', 'Down',
            *(['shift+Down']*5), 'shift+End')
        return selection(xdo).rstrip('\n') == CODE
    wait_for(selected, 35, 'Six formatted source lines were not selected')
    first = capture(run, xdo, '01-selected-code')
    xdo('key', 'ctrl+alt+shift+F6')
    wait_for(lambda: 'understand' in screen().lower(), 25, 'Question dialog missing')
    paste_question(xdo)
    xdo('key', 'Return')
    records = run / 'config/codeperch-analysis/projects'
    wait_for(lambda: any(records.glob('*/analyses/*/current')), 35, 'Native selection was not saved')
    pointer, = records.glob('*/analyses/*/current')
    review = committed_review(pointer)
    anchor = review['anchors'][0]
    assert review['questions'][0]['text'] == QUESTION
    assert (anchor['fromLine'], anchor['toLine'], anchor['sha256']) == (4, 9, hashlib.sha256(source.read_bytes()).hexdigest())
    return first, anchor['sha256']


def read_layout(run, xdo, wait_for, *, narrow=False):
    window, size = frame(xdo)
    if narrow:
        xdo('windowsize', '--sync', window, '1040', '680')
        time.sleep(.7)
        _, size = frame(xdo)
        assert (size['WIDTH'], size['HEIGHT']) == (1040, 680)
    def body_matches():
        # 重开时项目窗口先于工具窗口加载，两个版本均等到实际正文就绪。
        xdo('key', 'ctrl+alt+shift+F9', 'ctrl+alt+shift+F8')
        time.sleep(.5)
        xdo('mousemove', str(size['X'] + int(size['WIDTH'] * .83)), str(size['Y'] + 237), 'click', '1')
        body = clipboard(xdo)
        revision = '修订 1' if narrow else 'Revision 1'
        return QUESTION in body and CODE in body and revision in body
    try:
        wait_for(body_matches, 45, 'Complete question and indented code were not present in the review')
    except RuntimeError:
        capture(run, xdo, 'review-focus-failure')
        raise
    xdo('key', 'ctrl+Home')
    time.sleep(.4)
    header = capture(run, xdo, '03-narrow-question' if narrow else '02-wide-review')
    if not narrow:
        return [header]
    xdo('key', 'ctrl+End')
    time.sleep(.4)
    return [header, capture(run, xdo, '04-narrow-code')]
