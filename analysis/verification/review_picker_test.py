"""从真实下拉框按问题选择保存的审查，复核重启、编辑器焦点和原行。"""
import hashlib
import subprocess
import time

from library_follow_test import selection
from reading_audit import CODE, frame
from reply_audit_test import INTRO, NOTE, body

FIRST = '更新 0、1、2 行时，哪些订单会生成回执？'
SECOND = '这段判断能证明事务已经提交吗？'


def visible_titles(left, top):
    # 取两行真实问题，避开编辑器和右侧路径。在同一帧中识别两个根问题的关键字。
    image = subprocess.check_output(['import', '-window', 'root', '-crop', f'280x58+{left}+{top}', '+repage', 'png:-'])
    image = subprocess.check_output(['convert', '-', '-resize', '300%', '-colorspace', 'Gray', '-auto-level', 'png:-'], input=image)
    text = subprocess.run(['tesseract','stdin','stdout','-l','chi_sim+eng','--psm','6'], input=image, capture_output=True, check=True).stdout.decode()
    text = ''.join(text.split())
    return '订单' in text and '事务' in text


def check_questions(run, xdo, wait_for, original_id, imported_id, language, shot):
    from language_test import click_label
    _, g = frame(xdo)
    right = g['X'] + g['WIDTH']
    # 原生选择器在工具窗口的第一行。只识别展开后的列表区域。
    arrow = (str(right - 70), str(g['Y'] + 92))
    def open_list():
        xdo('mousemove', *arrow, 'click', '1')
        time.sleep(.3)
    open_list()
    wait_for(lambda: visible_titles(right - 477, g['Y'] + 104), 24, 'Saved question titles missing in open list')
    shot('picker-' + language)
    original_first = original_id < imported_id
    xdo('key', 'Home' if original_first else 'End', 'Return')
    def original():
        text = body(xdo)
        return FIRST in text and SECOND not in text and INTRO not in text
    wait_for(original, 25, 'Selected a different original question')
    nav = '返回原始行' if language == 'zh' else 'Return to original lines'
    click_label(run, xdo, wait_for, nav, (right-600,g['Y']+95,550,165))
    wait_for(lambda: selection(xdo) == CODE, 28, 'Returned Java selection changed')
    shot('picker-' + language + '-source')
    open_list()
    xdo('key', 'End' if original_first else 'Home', 'Return')
    def imported():
        text = body(xdo)
        return SECOND in text and INTRO in text and NOTE in text and FIRST not in text
    wait_for(imported, 25, 'Selected a different imported question or revision')
    return {'rootQuestions': [FIRST, SECOND], 'originalId': original_id,
            'importedId': imported_id, 'sourceClipboardSha256': hashlib.sha256(CODE.encode()).hexdigest()}
