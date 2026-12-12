"""在本地合成工程中通过公开导入入口读固定回复，两版使用同一内容。"""
import hashlib
import json
import re
from pathlib import Path
import subprocess
import time

from citation_test import clipboard
from library_follow_test import selection
from reading_audit import CODE, FOCUS_OPEN, QUESTION, capture, frame, select_and_ask
from selection_test import click_text, committed_review

FENCE = chr(96) * 3
BLOCKS = ('    if (affectedRows == 1) {\r\n\treturn true;  \r\n    }\r\n',
          '    return false;\n')
INTRO = 'Local fixture explanation · 仅当更新一行才应生成回执。'
REPLY = (INTRO + '\n\n' + FENCE + 'java\r\n' + BLOCKS[0] + FENCE +
         '\r\n\nThe fallback keeps a retry from creating a second receipt.\n' +
         FENCE + 'java\n' + BLOCKS[1] + FENCE + '\n\n事务是否提交仍需运行证据。')
NOTE = 'A later local review note.'
MOCK_ID = '00000000-0000-4000-8000-000000000056'


def click(run, xdo, wait_for, label):
    _, geo = frame(xdo)
    header = (geo['X'] + geo['WIDTH'] - 520, geo['Y'] + 45, 510, 190)
    direct = label == 'Return to original lines'
    button = label if direct else 'Actions'
    # 长回复的选区会干扰整屏识别。先点工具栏，再在已打开的菜单内寻找具体命令。
    wait_for(lambda: click_text(run, xdo, button, region=header), 30, 'Missing toolbar button ' + button)
    if direct:
        return
    point = dict(line.split('=', 1) for line in xdo('getmouselocation', '--shell').splitlines())
    menu = (max(0, int(point['X']) - 415), int(point['Y']) + 9, 472, 460)
    wait_for(lambda: click_text(run, xdo, label, region=menu), 30, 'Missing menu item ' + label)


def body(xdo):
    _, geo = frame(xdo)
    xdo('mousemove', str(geo['X'] + int(geo['WIDTH'] * .82)), str(geo['Y'] + 240), 'click', '1')
    return clipboard(xdo)


def show_file(run, xdo, screen, wait_for, path):
    click(run, xdo, wait_for, 'Import review')
    wait_for(lambda: 'file name' in screen().lower(), 30, 'Import chooser missing')
    xdo('type', str(path))
    xdo('key', 'Return')


def mock_review(original, identity, reply):
    review = committed_review(original)
    review['analysisId'] = identity
    review['revision'] = 2
    review['findings'] = [dict(id='f1', questionId='q1', status='INFERRED', text=reply,
                               evidenceIds=['e1'], reviewState=None, supersedes=None)]
    return review


def import_reply(run, xdo, screen, wait_for, original, identity, reply):
    review = mock_review(original, identity, reply)
    path = run / (identity + '.json')
    path.write_text(json.dumps(review, ensure_ascii=False))
    show_file(run, xdo, screen, wait_for, path)
    wait_for(lambda: 'bind root' in screen().lower(), 27, 'Root binding not shown')
    xdo('key', 'Return')
    ptr = original.parent.parent / identity / 'current'
    wait_for(lambda: ptr.exists() and committed_review(ptr) == review, 25, 'Local mock import failed')
    return ptr


def stress_replies(run, xdo, screen, wait_for, original):
    units = [FENCE + f'java\n  return {n};\n' + FENCE + '\n' for n in range(1, 34)]
    prefix = 'Large local reply · 最长输入\n' + ''.join(units) + '<html>literal</html>\n' + FENCE + 'java\n'
    huge = prefix + ('超长 text ' * 640)[:4096-len(prefix)]
    assert len(huge) == 4096
    ptr = import_reply(run, xdo, screen, wait_for, original, 'zz-long-reply-056', huge)
    def bounded():
        view = body(xdo)
        return ('Java block 32' in view and 'Java block 33' not in view
                and units[-1] in view and '<html>literal</html>' in view and huge[-200:] in view
                and 'The first 32' in view)
    wait_for(bounded, 30, 'Limit or literal fallback missing')
    xdo('key', '--delay', '140', 'shift+Tab', 'shift+Tab', 'space')
    xdo('key', '--delay', '40', *(['Down'] * 31), 'Return')
    wait_for(lambda: raw_clipboard() == b'  return 32;\n', 15, 'Last numbered block was not copied')
    before = ptr.read_bytes()
    invalid = mock_review(original, 'zz-invalid-056', huge + 'x')
    path = run / 'oversized.json'
    path.write_text(json.dumps(invalid, ensure_ascii=False))
    show_file(run, xdo, screen, wait_for, path)
    wait_for(lambda: 'invalid_record' in screen().lower(), 25, 'Oversized response not rejected')
    xdo('key', 'Return')
    assert ptr.read_bytes() == before and not (original.parent.parent / invalid['analysisId']).exists()
    return {'acceptedCharacters':len(huge), 'rejectedCharacters':len(huge)+1,
            'formattedBlocks':32, 'lastBlockCopied':32, 'overflowLiteral':True, 'unclosedFenceLiteral':True}


def raw_clipboard():
    helper = Path(__file__).with_name('ReadSelection.java')
    proc = subprocess.run(['java', str(helper)], capture_output=True, timeout=15)
    return proc.stdout if proc.returncode == 0 else b''


def copy_menu_visible(xdo):
    _, geo = frame(xdo)
    x, y, w, h = (geo[key] for key in ('X','Y','WIDTH','HEIGHT'))
    # 只有弹出菜单会在同一行显示编号和夹具第二段的首行。正文中二者分行显示。
    # 长问题会让整栏 OCR 把菜单和正文合并。先取右上角弹出菜单，再兼容旧版宽区域。
    header = f"399x156+{x+w-418}+{y+78}"
    rect = f"{w-w//2}x{int(h*.58)}+{x+w//2}+{y+int(h*.09)}"
    for region, scale in ((header, '250%'), (rect, '200%')):
        pic = subprocess.check_output(['import','-window','root','-crop',region,'+repage',
                                       '-resize',scale,'-colorspace','Gray','png:-'])
        text = subprocess.run(['tesseract','stdin','stdout','--psm','11'],input=pic,
                              capture_output=True,check=True).stdout.decode()
        if any(re.search(r'\b2\s*[-·•:.–—]?\s*return\s+false\b', line, re.I)
               for line in text.splitlines()):
            return True
    return False


def focus_backward(run, xdo, wait_for, target, name):
    # 等待 Swing 报告本次焦点交接，使下一键有明确的接收组件。
    log = run / 'log/idea.log'
    start = log.stat().st_size
    xdo('key', 'shift+Tab')
    def focused():
        with log.open('rb') as stream:
            stream.seek(start)
            events = [line.rsplit(b'] on ', 1)[-1] for line in stream
                      if b'java.awt.focus.DefaultKeyboardFocusManager - java.awt.event.FocusEvent[FOCUS_GAINED,' in line]
        if not events:
            return False
        component = events[-1].decode(errors='replace')
        if target == 'copy':
            return component.startswith('org.codeperch.analysis.idea.ReviewCopy[')
        return component.startswith('javax.swing.JButton[') and re.search(r',text=(Actions|操作),', component) is not None
    try:
        wait_for(focused, 12, f'{name}: keyboard focus did not reach {target}')
    except RuntimeError:
        capture(run, xdo, name + '-' + target + '-focus-failure')
        raise


def copy_blocks(run, xdo, wait_for, screens, name, history=False, reactivate=False, observe_focus=False):
    def press_space():
        if not observe_focus:
            xdo('keydown', 'space', 'sleep', '0.12', 'keyup', 'space')
            return
        # Swing 按钮在松键时触发。观察完整手势后再截屏，单次失败不补发按键。
        log = run / 'log/idea.log'
        offset = log.stat().st_size
        xdo('keydown', 'space', 'sleep', '0.12', 'keyup', 'space')
        def delivered():
            with log.open('rb') as stream:
                stream.seek(offset)
                events = stream.read()
            down = events.find(b'>>> java.awt.event.KeyEvent[KEY_PRESSED,keyCode=32,')
            return down >= 0 and b'>>> java.awt.event.KeyEvent[KEY_RELEASED,keyCode=32,' in events[down:]
        try:
            wait_for(delivered, 8, name + ': incomplete native Space key gesture')
        except RuntimeError:
            capture(run, xdo, name + '-space-failure')
            raise
    if reactivate:
        xdo('key', '--delay', '160', FOCUS_OPEN, 'ctrl+End')
        time.sleep(.35)
    # 从正在阅读的编辑器出发，完全使用键盘操作和系统剪贴板。
    if observe_focus:
        if not history:
            focus_backward(run, xdo, wait_for, 'actions', name)
        focus_backward(run, xdo, wait_for, 'copy', name)
        screens.append(capture(run, xdo, name + '-focused'))
        press_space()
    else:
        if not history:
            xdo('key', 'shift+Tab')
            time.sleep(.25)
        xdo('key', 'shift+Tab')
        time.sleep(.25)
        press_space()
    def menu(expected):
        try:
            wait_for(lambda: copy_menu_visible(xdo) == expected, 12,
                     f'{name}: expected visible copy menu = {expected}')
        except RuntimeError:
            (run / (name + '-focus-clipboard.bin')).write_bytes(raw_clipboard())
            capture(run, xdo, name + '-focus-failure')
            raise
    menu(True)
    screens.append(capture(run, xdo, name))
    xdo('key', 'Escape')
    menu(False)
    press_space()
    menu(True)
    xdo('key', 'Return')
    for i, code in enumerate(BLOCKS):
        if i:
            press_space()
            menu(True)
            xdo('key', '--delay', '160', 'Down', 'Return')
        try:
            wait_for(lambda: raw_clipboard() == code.encode(), 12, 'System clipboard differs for block '+str(i + 1))
        except RuntimeError:
            (run / 'copy-failure.bin').write_bytes(raw_clipboard())
            capture(run, xdo, 'copy-failure')
            raise
    return [hashlib.sha256(code.encode()).hexdigest() for code in BLOCKS]


def review(sdk, project, run, env, xdo, screen, wait_for, scenario):
    focus_audit = scenario == 'focus-audit'
    focus_keys = scenario in ('focus-audit', 'focus-baseline')
    open_key = FOCUS_OPEN if focus_keys else 'ctrl+alt+shift+F8'
    screens = []
    if focus_audit:
        wait_for(lambda: 'Open the context menu and choose “Analyze with CodePerch”' in body(xdo),
                 30, 'First-use instruction not in the installed review')
        xdo('key', 'ctrl+Home')
        screens.append(capture(run, xdo, '00-empty-entry'))
    first, digest = select_and_ask(sdk, project, run, env, xdo, screen, wait_for, context_menu=focus_keys)
    original, = (run / 'config/codeperch-analysis/projects').glob('*/analyses/*/current')
    wait_for(lambda: QUESTION in body(xdo), 25, 'Question did not reach the review')
    xdo('key', 'ctrl+Home')
    screens.extend((first, capture(run, xdo, '02-question')))
    improved = scenario != 'reply-baseline'
    facts = {}
    if improved:
        if focus_audit:
            xdo('key', open_key, 'ctrl+End')
            facts['entry'] = 'Java selection > editor context menu > Analyze with CodePerch'
        xdo('key', '--delay', '160', 'shift+Tab', 'shift+Tab', 'space')
        wait_for(lambda: raw_clipboard() == CODE.encode(), 12, 'Original selected code copy changed')
        facts['originalClipboardSha256'] = hashlib.sha256(CODE.encode()).hexdigest()
        facts['largeReply'] = stress_replies(run, xdo, screen, wait_for, original)
    ptr = import_reply(run, xdo, screen, wait_for, original, MOCK_ID, REPLY)
    wait_for(lambda: INTRO in body(xdo), 30, 'Imported finding not in reader')
    xdo('key', 'ctrl+End')
    time.sleep(.4)
    screens.append(capture(run, xdo, '03-answer'))
    if improved:
        view = body(xdo)
        assert 'Java block 1' in view and 'Java block 2' in view and FENCE not in view
        xdo('key', 'ctrl+End')
        facts['wideClipboardSha256'] = copy_blocks(run, xdo, wait_for, screens, '09-wide-copy',
                                                  reactivate=focus_audit, observe_focus=focus_audit)
    xdo('key', 'ctrl+alt+shift+F9')
    wait_for(lambda: click_text(run, xdo, 'Show cited evidence'), 25, 'Citations unavailable')
    wait_for(lambda: 'Evidence e1' in body(xdo), 25, 'Missing recorded evidence')
    xdo('key', 'ctrl+End')
    screens.append(capture(run, xdo, '04-evidence'))
    if improved:
        xdo('key', '--delay', '160', 'Tab', 'Tab', 'space')
    else:
        wait_for(lambda: click_text(run, xdo, 'Open cited evidence'), 20, 'Open citation missing')
    wait_for(lambda: selection(xdo) in (CODE, CODE+'\n'), 25, 'Original citation mismatch')
    screens.append(capture(run, xdo, '05-source'))
    if focus_audit:
        facts['sourceEditorCtrlC'] = 'original selected Java lines 4–9'
        xdo('key', open_key)
        wait_for(lambda: INTRO in clipboard(xdo), 15, 'Reopening from source did not focus saved text')
        xdo('key', 'ctrl+End')
        facts['entryFromSourceClipboardSha256'] = copy_blocks(run, xdo, wait_for, screens, '14-from-source',
                                                             observe_focus=True)
        xdo('key', '--delay', '160', 'shift+Tab', 'space')
        wait_for(lambda: selection(xdo) in (CODE, CODE+'\n'), 25, 'Source editor did not copy its selection')
    source = project / 'src/main/java/demo/ReceiptPolicy.java'
    assert hashlib.sha256(source.read_bytes()).hexdigest() == digest
    xdo('key', '--delay', '160', 'Right', 'End')
    if improved:
        # 纯行尾空格可能被 IDEA 在下一次保存时清除。注释让历史校验有稳定的不同版本。
        xdo('type', ' // local audit revision')
    else:
        xdo('key', 'space')
    xdo('key', 'ctrl+s')
    wait_for(lambda: hashlib.sha256(source.read_bytes()).hexdigest() != digest, 20, 'Fixture did not change')
    xdo('key', open_key)
    click(run, xdo, wait_for, 'Return to original lines')
    wait_for(lambda: any(t in screen().lower() for t in ('version or range', 'source_drift', 'source has changed', 'recorded version differs')), 24, 'Changed source not reported')
    screens.append(capture(run, xdo, '06-drift'))
    xdo('key', 'Return')
    if improved:
        wait_for(lambda: 'showing saved evidence' in screen().lower(), 20, 'Persistent source-change notice missing')
        screens.append(capture(run, xdo, '10-saved-evidence'))
        facts['changedSource'] = 'SOURCE_DRIFT'
    click(run, xdo, wait_for, 'Pin finding')
    wait_for(lambda: 'interpretation' in screen().lower(), 22, 'Pin prompt missing')
    xdo('type', NOTE)
    xdo('key', 'Return')
    wait_for(lambda: committed_review(ptr)['revision'] == 3, 22, 'Second revision missing')
    click(run, xdo, wait_for, 'Recent revisions')
    wait_for(lambda: 'revision 3' in screen().lower(), 20, 'Revision picker missing')
    # 原生选择框以最新修订为首项。通过实际读回早期正文证明历史没有混入较新的记录。
    xdo('mousemove', '1260', '458', 'click', '1')
    xdo('key', '--delay', '160', 'Home', 'Down', 'Return')
    time.sleep(.4)
    xdo('mousemove', '1114', '501', 'click', '1')
    def prior_revision():
        xdo('mousemove', '1100', '390', 'click', '1')
        text = clipboard(xdo)
        return (INTRO in text and NOTE not in text and QUESTION in text
                and (not improved or ('Saved revision 2' in text and 'SOURCE_DRIFT' in text)))
    try:
        wait_for(prior_revision, 25, 'Saved revision 2 content missing')
    except RuntimeError:
        capture(run, xdo, 'revision-failure')
        raise
    xdo('key','ctrl+Home')
    screens.append(capture(run, xdo, '07-history'))
    if improved:
        facts['historyClipboardSha256'] = copy_blocks(run, xdo, wait_for, screens, '11-history-copy',
                                                      history=True, observe_focus=focus_audit)
    xdo('key', 'Escape')
    if improved:
        # 仅移走本次自建工程的文件。重开后真实导航应拒绝已失效的位置。
        source.rename(source.with_suffix('.unavailable'))
    return {**facts, 'screens':screens, 'sourceSha256':digest, 'mockTransport':'local public JSON import',
            'sourceRange':[4,9], 'historyRevision':2, 'revision':3, 'sourceRangeVerifiedInEditor':True,
            'sourceNavigation':'keyboard' if improved else 'click'}


def reopen(project, run, xdo, screen, wait_for, facts, scenario, locale='zh-CN', theme='light', prefix=''):
    focus_keys = scenario in ('focus-audit', 'focus-baseline')
    def ready():
        try:
            return frame(xdo)[1]['WIDTH'] >= 1000
        except (subprocess.CalledProcessError, IndexError):
            return False
    wait_for(ready, 50, 'Reopened project frame missing')
    window,_ = frame(xdo)
    xdo('windowsize','--sync',window,'1040','680')
    xdo('key', FOCUS_OPEN if focus_keys else 'ctrl+alt+shift+F8')
    wait_for(lambda: INTRO in body(xdo) and NOTE in body(xdo), 40, 'Reopened explanation missing')
    xdo('key','ctrl+End')
    time.sleep(.4)
    shot = capture(run, xdo, prefix+'08-narrow-reopened')
    assert (shot['width'], shot['height']) == (1040, 680)
    facts['screens'].append(shot)
    if scenario == 'focus-audit':
        # 短项目树下方是空白背景。正文可能带蓝色选区，也可能被 IDEA 通知盖住。
        patch = f"40x30+{int(shot['width'] * .16)}+{int(shot['height'] * .60)}"
        level = float(subprocess.check_output(['convert', str(run / shot['file']), '-crop', patch,
                      '+repage', '-colorspace', 'Gray', '-format', '%[fx:mean]', 'info:']))
        assert level < .3 if theme == 'dark' else level > .7, (theme, level)
        facts['projectBackgroundLevel'] = round(level, 3)
    facts['reopenedLocale'] = locale
    facts['reopenedTheme'] = theme
    if scenario != 'reply-baseline':
        view = body(xdo)
        label = 'Java 代码块 2' if locale == 'zh-CN' else 'Java block 2'
        assert label in view and FENCE not in view
        xdo('key','ctrl+End')
        facts['narrowClipboardSha256'] = copy_blocks(run, xdo, wait_for, facts['screens'],
            prefix+'12-narrow-copy', reactivate=focus_keys, observe_focus=scenario=='focus-audit')
        xdo('key','--delay','160','shift+Tab','space')
        def missing_dialog():
            # 对话框居于项目窗口中央。按实际窗口位置裁剪，避开两侧不同主题的通知。
            _, geo = frame(xdo)
            crop = f"630x290+{geo['X'] + 205}+{geo['Y'] + 186}"
            source = run / 'window.png'
            subprocess.run(['import', '-window', 'root', str(source)], check=True)
            pic = subprocess.check_output(['convert', str(source), '-crop', crop, '+repage',
                     '-resize', '220%', '-colorspace', 'Gray', '-auto-level', 'png:-'])
            text = subprocess.run(['tesseract', 'stdin', 'stdout', '--psm', '6'],
                                  input=pic, capture_output=True, check=True).stdout.decode().lower()
            return re.search(r'\bmissing[ _-]+source\b', text) is not None
        wait_for(missing_dialog, 25, 'Missing-source navigation not reported')
        facts['screens'].append(capture(run, xdo, prefix+'13-missing-source'))
        xdo('key','Return')
        facts['missingSource'] = 'MISSING_SOURCE'
