"""自建双问题项目，使用 IDEA 当前按键映射、真实分隔条和系统剪贴板。"""
import errno
import hashlib
import json
import os
import time

from library_follow_test import selection
from reading_audit import CODE, FOCUS_OPEN, frame
from reply_audit_test import BLOCKS, INTRO, NOTE, body, raw_clipboard
from review_picker_test import FIRST, SECOND


def verify_workspace(run, xdo, wait_for, original, imported, lang, shot, *, check_digest=False):
    _, bounds = frame(xdo)
    right, top = bounds['X'] + bounds['WIDTH'], bounds['Y']
    narrow, wide = right - 495, right - 830
    first, second = ('Home', 'End') if original.parent.name < imported.parent.name else ('End', 'Home')

    def keys(*values):
        xdo('key', '--delay', '115', *values)
        time.sleep(.35)

    def resize(start, end):
        xdo('mousemove', str(start), '505', 'mousedown', '1')
        for i in range(1, 16):
            xdo('mousemove', str(round(start + (end-start)*i/15)), '505')
        xdo('mouseup', '1')
        time.sleep(.7)

    def matches(start, present, absent):
        text = body(xdo)
        return start in text and all(item in text for item in present) and all(item not in text for item in absent)

    def current():
        return matches(SECOND, (INTRO, NOTE), (FIRST,))

    wait_for(current, 20, 'Current question missing')
    keys('ctrl+End', 'Tab', 'space')
    evidence = '依据 e1' if lang == 'zh' else 'Evidence e1'
    wait_for(lambda: matches(SECOND, (INTRO, evidence), (FIRST,)), 20, 'Cited source missing')
    keys('ctrl+End')
    shot('evidence-' + lang)
    keys('Tab', 'Tab', 'space')
    wait_for(lambda: selection(xdo).rstrip('\n') == CODE, 18, 'Citation opened a different range')
    keys(FOCUS_OPEN)
    wait_for(current, 15, 'Could not resume the review from source')
    keys('ctrl+Home', 'ctrl+alt+Left')
    shot('list-' + lang)
    keys(first, 'Return')
    wait_for(lambda: matches(FIRST, (CODE,), (SECOND, INTRO)), 18, 'Wrong question via keyboard')
    # 先明确选中另一个字符，避免把原有编辑器选区误当成 F4 的导航结果。
    keys('ctrl+Home', 'Escape')
    keys('ctrl+Home', 'shift+Right')
    assert selection(xdo) == 'p'
    keys(FOCUS_OPEN)
    keys('F4')
    wait_for(lambda: selection(xdo) == CODE, 20, 'F4 did not select lines 4–9')
    shot('source-' + lang)
    keys(FOCUS_OPEN)
    keys('Escape')
    assert selection(xdo) == CODE, 'Esc did not return to editor'
    keys(FOCUS_OPEN, 'ctrl+alt+Left', 'Return')
    assert matches(FIRST, (CODE,), (SECOND, INTRO)), 'Back lost the selected row'
    keys('ctrl+Home', 'ctrl+alt+Left')
    xdo('key','--delay','12', second, first, second, 'Return')
    wait_for(current, 20, 'Late result replaced the selected review')
    keys('ctrl+Home')
    resize(narrow, wide)
    shot('wide-' + lang)
    assert current()
    if lang == 'zh':
        # 只延迟本次 Xvfb 自建项目的 A。IDE 读线程已打开管道才进入 B，不给插件加测试开关。
        assert original.is_relative_to(run / 'config/codeperch-analysis/projects')
        saved = original.read_bytes()
        held = run / 'original.current'
        original.rename(held)
        writer = None
        def reader_waiting():
            nonlocal writer
            try:
                writer = os.open(original, os.O_WRONLY | os.O_NONBLOCK)
            except OSError as e:
                if e.errno != errno.ENXIO:
                    raise
                return False
            return True
        try:
            os.mkfifo(original, 0o600)
            keys('ctrl+Home', 'ctrl+alt+Left', first)
            wait_for(reader_waiting, 10, 'Expected a pending read of A')
            shot('loading-' + lang)
            keys(second, 'Return')
            wait_for(current, 12, 'Could not read B while A was pending')
            os.write(writer, saved)
        finally:
            if writer is not None:
                os.close(writer)
            held.replace(original)
        time.sleep(.8)
        assert current(), 'A appeared after B'
        target, contents, altered = original, saved, b'broken fixture'
        if check_digest:
            # 文件名和 current 均不改，只替换仍符合协议的根问题，检验从磁盘读出的原始字节。
            digest = json.loads(saved)['reviewHash'] if saved.startswith(b'{') else saved.decode('ascii')
            target = original.with_name(digest + '.json')
            contents = target.read_bytes()
            assert hashlib.sha256(contents).hexdigest() == digest
            altered = contents.replace(FIRST.encode(), SECOND.encode())
            assert json.loads(altered)['questions'][0]['text'] == SECOND
        try:
            target.write_bytes(altered)
            keys('ctrl+Home', 'ctrl+alt+Left', first, 'Return')
            time.sleep(.6)
            shot('error-' + lang)
        finally:
            target.write_bytes(contents)
        keys('space')
        wait_for(lambda: matches(FIRST, (CODE,), (SECOND, INTRO)), 15, 'Retry failed')
        keys('ctrl+Home', 'ctrl+alt+Left', second, 'Return')
        wait_for(current, 15, 'B unavailable after retry')
    keys('ctrl+Home', 'shift+Tab', 'shift+Tab', 'shift+Tab', 'space')
    time.sleep(.7)
    keys('End', 'Return', 'Return')
    wait_for(lambda: matches(SECOND, (INTRO,), (FIRST, NOTE)), 20, 'Read-only revision 2 missing')
    keys('ctrl+End','ctrl+shift+Left')
    token = selection(xdo)
    assert len(token) == 64 and all(c in '0123456789abcdef' for c in token)
    for start, end, view in [(wide,narrow,'narrow'), (narrow,wide,'wide'), (wide,narrow,'restored')]:
        resize(start, end)
        assert selection(xdo) == token, 'Resizing lost selection'
        shot('history-' + view + '-' + lang)
    assert matches(SECOND, (INTRO,), (FIRST, NOTE))
    keys('ctrl+Home', 'shift+Tab', 'shift+Tab', 'space')
    shot('history-copy-' + lang)
    keys('Return')
    wait_for(lambda: raw_clipboard() == BLOCKS[0].encode(), 15, 'History copy changed')
    assert matches(SECOND, (INTRO,), (FIRST, NOTE))
    keys('ctrl+Home', 'shift+Tab', 'space')
    wait_for(current, 20, 'Could not return to latest')
    keys('ctrl+Home')
    return {'rootQuestions': [FIRST, SECOND], 'originalId': original.parent.name,
            'importedId': imported.parent.name, 'historyRevision': 2, 'currentRevision': 3,
            'selectionAfterResize': token, 'changedSnapshotRetried': check_digest and lang == 'zh',
            'sourceClipboardSha256': hashlib.sha256(CODE.encode()).hexdigest()}
