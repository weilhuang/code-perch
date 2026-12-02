"""在本地合成工程中通过公开导入入口读固定回复，两版使用同一内容。"""
import hashlib
import json
from pathlib import Path
import subprocess
import time

from citation_test import clipboard
from library_follow_test import selection
from reading_audit import CODE, QUESTION, capture, frame, select_and_ask
from selection_test import click_command, click_text, committed_review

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
    wait_for(lambda: click_command(run, xdo, label), 30, 'Missing ' + label)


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


def copy_blocks(run, xdo, wait_for, screens, name, history=False):
    # 从正在阅读的编辑器出发，完全使用键盘操作和系统剪贴板。
    if not history:
        xdo('key', 'shift+Tab')
    xdo('key', '--delay', '150', 'shift+Tab', 'space')
    time.sleep(.4)
    screens.append(capture(run, xdo, name))
    xdo('key', '--delay', '160', 'Escape', 'space', 'Return')
    for i, code in enumerate(BLOCKS):
        if i:
            xdo('key', '--delay', '160', 'space', 'Down', 'Return')
        try:
            wait_for(lambda: raw_clipboard() == code.encode(), 12, 'System clipboard differs for block '+str(i + 1))
        except RuntimeError:
            (run / 'copy-failure.bin').write_bytes(raw_clipboard())
            capture(run, xdo, 'copy-failure')
            raise
    return [hashlib.sha256(code.encode()).hexdigest() for code in BLOCKS]


def review(sdk, project, run, env, xdo, screen, wait_for, scenario):
    first, digest = select_and_ask(sdk, project, run, env, xdo, screen, wait_for)
    original, = (run / 'config/codeperch-analysis/projects').glob('*/analyses/*/current')
    wait_for(lambda: QUESTION in body(xdo), 25, 'Question did not reach the review')
    xdo('key', 'ctrl+Home')
    screens = [first, capture(run, xdo, '02-question')]
    improved = scenario == 'reply-audit'
    facts = {}
    if improved:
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
        facts['wideClipboardSha256'] = copy_blocks(run, xdo, wait_for, screens, '09-wide-copy')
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
    xdo('key', 'ctrl+alt+shift+F8')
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
        facts['historyClipboardSha256'] = copy_blocks(run, xdo, wait_for, screens,
                                                     '11-history-copy', history=True)
    xdo('key', 'Escape')
    if improved:
        # 仅移走本次自建工程的文件。重开后真实导航应拒绝已失效的位置。
        source.rename(source.with_suffix('.unavailable'))
    return {**facts, 'screens':screens, 'sourceSha256':digest, 'mockTransport':'local public JSON import',
            'sourceRange':[4,9], 'historyRevision':2, 'revision':3}


def reopen(project, run, xdo, screen, wait_for, facts, scenario):
    def ready():
        try:
            return frame(xdo)[1]['WIDTH'] >= 1000
        except (subprocess.CalledProcessError, IndexError):
            return False
    wait_for(ready, 50, 'Reopened project frame missing')
    window,_ = frame(xdo)
    xdo('windowsize','--sync',window,'1040','680')
    xdo('key','ctrl+alt+shift+F8')
    wait_for(lambda: INTRO in body(xdo) and NOTE in body(xdo), 40, 'Reopened explanation missing')
    xdo('key','ctrl+End')
    time.sleep(.4)
    facts['screens'].append(capture(run, xdo, '08-narrow-reopened'))
    facts['reopenedLocale']='zh-CN'
    facts['sourceRangeVerifiedInEditor'] = True
    facts['sourceNavigation'] = 'keyboard' if scenario == 'reply-audit' else 'click'
    if scenario == 'reply-audit':
        view = body(xdo)
        assert 'Java 代码块 2' in view and FENCE not in view
        xdo('key','ctrl+End')
        facts['narrowClipboardSha256'] = copy_blocks(run, xdo, wait_for, facts['screens'], '12-narrow-copy')
        xdo('key','--delay','160','shift+Tab','space')
        def missing_dialog():
            if 'missing_source' in screen().lower():
                return True
            # 中文对话框旁的通知会改变整屏 OCR 的段落划分，再以单栏识别同一张截图。
            text = subprocess.check_output(['tesseract', str(run / 'window.png'), 'stdout',
                                            '--psm', '6'], text=True, stderr=subprocess.DEVNULL)
            return 'missing_source' in text.lower()
        wait_for(missing_dialog, 25, 'Missing-source navigation not reported')
        facts['screens'].append(capture(run, xdo, '13-missing-source'))
        xdo('key','Return')
        facts['missingSource'] = 'MISSING_SOURCE'
