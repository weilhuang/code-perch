"""在英文 IDEA 中操作插件语言、剪贴板和历史。使用 Xvfb、xdotool 和中英文 Tesseract。"""
import csv
import hashlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET
import zipfile

from install_test import install, verify_install
from library_follow_test import selection
from reading_audit import CODE, FOCUS_OPEN, QUESTION, capture, frame, paste_question
from reply_audit_test import INTRO, MOCK_ID, NOTE, REPLY, body, copy_blocks, mock_review, raw_clipboard
from selection_test import click_text, committed_review

EMPTY_ZH = '暂无已保存的问题\n\n在 Java 编辑器中选中源码行，打开右键菜单，选择“用 CodePerch 分析”。'
EMPTY_EN = 'No saved questions\n\nSelect lines in a Java editor. Open the context menu and choose “Analyze with CodePerch”.'


def locate(run, label, region):
    """按当前屏幕的行识别完整标签，返回匹配词的屏幕坐标。"""
    x, y, w, h = region
    pic = subprocess.check_output(['import', '-window', 'root', '-crop', f'{w}x{h}+{x}+{y}', '+repage', 'png:-'])
    pic = subprocess.check_output(['convert', '-', '-resize', '240%', '-colorspace', 'Gray', '-auto-level', 'png:-'], input=pic)
    data = subprocess.run(['tesseract', 'stdin', 'stdout', '-l', 'chi_sim+eng', '--psm', '11', 'tsv'],
                          input=pic, capture_output=True, check=True).stdout.decode()
    lines = {}
    for item in csv.DictReader(io.StringIO(data), delimiter='\t'):
        word = item['text'].strip()
        if word:
            line = (item['block_num'], item['par_num'], item['line_num'])
            lines.setdefault(line, []).append(item)
    tag = ''.join(label.lower().split())
    for words in lines.values():
        for n, first in enumerate(words):
            if ''.join(v['text'] for v in words[n:]).lower().startswith(tag):
                return (str(x + round((int(first['left']) + int(first['width']) / 2) / 2.4)),
                        str(y + round((int(first['top']) + int(first['height']) / 2) / 2.4)))
    return None


def click_label(run, xdo, wait_for, label, region):
    def click():
        point = locate(run, label, region)
        if point:
            xdo('mousemove', *point, 'click', '1')
            return True
        return False
    wait_for(click, 25, 'Missing visible label ' + label)


def dialog(xdo, name):
    try:
        return bool(xdo('search', '--onlyvisible', '--name', '^Settings( – order-review)?$' if name == 'Settings' else '^' + name + '$'))
    except subprocess.CalledProcessError:
        return False


def action(xdo, command, legacy=False):
    # 正文前一个焦点是“操作”。菜单首项固定发现，尾部是导入和界面语言。
    body(xdo)
    xdo('key','--delay','170','ctrl+End','shift+Tab')
    time.sleep(.2)
    xdo('keydown','space','sleep','.12','keyup','space')
    time.sleep(.3)
    keys = {'pin':[], 'settings':['Up'], 'import':['Up'] if legacy else ['Up','Up']}
    xdo('key','--delay','160',*keys[command],'Return')


def saved_choice(config):
    p = config / 'options/codeperch-language.xml'
    if not p.exists():
        return None
    option = ET.parse(p).find(".//option[@name='language']")
    return None if option is None else option.get("value")


def host_language(config):
    registry = config / 'early-access-registry.txt'
    lines = registry.read_text().splitlines() if registry.exists() else []
    return dict(zip(lines[::2], lines[1::2])).get('i18n.locale') or 'en'


def plugin_version(archive):
    with zipfile.ZipFile(archive) as package:
        jar, = (name for name in package.namelist()
                if '/lib/idea-plugin-' in name and name.endswith('.jar') and 'searchableOptions' not in name)
        with zipfile.ZipFile(io.BytesIO(package.read(jar))) as plugin:
            xml = ET.fromstring(plugin.read('META-INF/plugin.xml'))
    assert xml.findtext('id') == 'com.github.weilhuang.codeperch.analysis'
    return xml.findtext('version')


def workspace(package):
    return tuple(map(int, plugin_version(package).split('.'))) >= (0, 1, 61)


def verify(sdk, project, run, env, xdo, screen, wait_for, restart, first_archive, archive, *, check_picker=False):
    from review_picker_test import FIRST, SECOND, check_questions
    question = FIRST if check_picker else QUESTION
    imported_question = SECOND if check_picker else QUESTION
    config = run / 'config'
    previous = plugin_version(first_archive) if first_archive != archive else None
    assert previous in (None, '0.1.57', '0.1.58', '0.1.60', '0.1.61')
    modern = workspace(first_archive)
    legacy = previous == '0.1.57'
    screenshots = []
    def shot(name):
        screenshots.append(capture(run, xdo, name))
    def read(marker):
        wait_for(lambda: marker in body(xdo), 35, 'Reader missing ' + marker[:32])
        xdo('key', 'ctrl+Home')
        time.sleep(.25)
    def enter_window():
        xdo('key', FOCUS_OPEN)
        xdo('key', 'ctrl+alt+shift+F9')
    assert saved_choice(config) is None and host_language(config).lower().startswith('en')
    assert 'File' in screen() or 'Project' in screen()
    empty = EMPTY_EN if legacy else EMPTY_ZH
    def find_actions():
        xdo('key','ctrl+shift+a')
        # 首次动态安装插件后，查找动作窗口有时晚于键盘事件出现。
        wait_for(lambda: locate(run, 'Actions', (361,170,713,70)), 20, 'Find Action not ready')
        xdo('type','--delay','70','CodePerch')
    xdo('key','Escape','Escape','ctrl+alt+shift+F9')
    find_actions()
    open_label = 'Open CodePerch Analysis' if legacy else '打开 CodePerch 分析'
    results = (370,240,697,420)
    wait_for(lambda: locate(run, open_label, results), 35, 'Open window action missing')
    shot('00-window-action')
    click_label(run,xdo,wait_for,open_label,results)
    xdo('key','Return')
    if modern:
        empty = '从源码开始审查'
        wait_for(lambda: locate(run, empty, (962,338,385,270)), 25, 'Missing selection entry')
    else:
        read(empty)
    shot('01-first-use')
    if modern:
        xdo('key','space')
        time.sleep(.85)
        xdo('type','ReceiptPolicy.java')
        wait_for(lambda: 'receiptpolicy' in screen().lower(), 20, 'Find file from selection entry missing')
        shot('01-select-source')
        xdo('key','Return')
        time.sleep(.9)
    src = project / 'src/main/java/demo/ReceiptPolicy.java'
    source_hash = hashlib.sha256(src.read_bytes()).hexdigest()
    def editor_action(chinese, name, create, check_settings=True):
        subprocess.run([sdk / 'bin/idea', '--line', '4', str(src)], env=env, capture_output=True, check=True, timeout=40)
        wait_for(lambda: 'ReceiptPolicy' in screen(), 45, 'Java source missing')
        def select():
            xdo('mousemove', '700', '165', 'click', '1')
            xdo('key', '--delay', '90', 'ctrl+shift+KP_Add','ctrl+Home','Down','Down','Down', *(['shift+Down']*5), 'shift+End')
            return selection(xdo).rstrip('\n') == CODE
        wait_for(select, 30, 'Source editor Ctrl+C changed')
        label = '用 CodePerch 分析' if chinese else 'Analyze with CodePerch'
        # 搜索词仅含产品名。完整本地化名称只可能出现在原生 Find Action 结果行中。
        find_actions()
        results = (370,240,697,420)
        wait_for(lambda: locate(run, label, results), 30, 'Find Action missing ' + label)
        if check_settings:
            option = '界面语言' if chinese else 'Interface language'
            wait_for(lambda: locate(run, option, results), 30, 'Settings search missing ' + option)
        shot(name+'-find-action')
        xdo('key','Escape')
        time.sleep(.4)
        xdo('key', 'Menu')
        area = (28, 58, 875, 797)
        wait_for(lambda: locate(run, label, area), 30, 'Editor menu missing ' + label)
        shot(name+'-editor-menu')
        if create:
            click_label(run, xdo, wait_for, label, area)
            wait_for(lambda: dialog(xdo, 'CodePerch'), 25, 'Question dialog missing')
        else:
            xdo('key','Escape')
    editor_action(not legacy, '02-en-old' if legacy else '02-zh', True, check_settings=previous is None)
    paste_question(xdo, question)
    xdo('key', 'Return')
    roots = config / 'codeperch-analysis/projects'
    wait_for(lambda: any(roots.glob('*/analyses/*/current')), 35, 'Question was not saved')
    original, = roots.glob('*/analyses/*/current')
    source_review = committed_review(original)
    assert source_review['questions'][0]['text'] == question
    anchor = source_review['anchors'][0]
    assert (anchor['fromLine'],anchor['toLine'],anchor['sha256']) == (4,9,source_hash)
    read(question)
    xdo('key', FOCUS_OPEN)
    time.sleep(.5)
    xdo('key', '--delay', '185', 'ctrl+End', 'shift+Tab', 'shift+Tab')
    time.sleep(.25)
    xdo('keydown','space','sleep','.12','keyup','space')
    wait_for(lambda: raw_clipboard() == CODE.encode(), 15, 'Plugin source copy changed')
    path = run / 'reply.json'
    sample = mock_review(original, MOCK_ID, REPLY)
    if check_picker:
        assert sample['questions'][0]['id'] == sample['rootQuestionId']
        sample['questions'][0]['text'] = imported_question
    path.write_text(json.dumps(sample, ensure_ascii=False))
    action(xdo, 'import', legacy=legacy)
    wait_for(lambda: 'file name' in screen().lower(), 30, 'Import file chooser missing')
    xdo('type', str(path))
    xdo('key', 'Return')
    wait_for(lambda: dialog(xdo, 'Import review' if legacy else '导入分析'), 30, 'Root binding dialog missing')
    xdo('key', 'Return')
    ptr = original.parent.parent / MOCK_ID / 'current'
    wait_for(lambda: ptr.is_file() and committed_review(ptr) == sample, 30, 'Imported text changed')
    read(INTRO)
    action(xdo, 'pin')
    wait_for(lambda: dialog(xdo, 'Pin finding' if legacy else '固定发现'), 25, 'Pin dialog missing')
    xdo('type', NOTE)
    xdo('key','Return')
    wait_for(lambda: committed_review(ptr)['revision'] == 3, 25, 'Pinned finding missing')
    def history():
        return {str(f.relative_to(roots)):hashlib.sha256(f.read_bytes()).hexdigest()
                for f in sorted(roots.glob('*/analyses/*/*')) if f.is_file()}
    saved = history()
    def choose_review():
        enter_window()
        if modern:
            time.sleep(.7)
            xdo('key','Home' if MOCK_ID < original.parent.name else 'End','Return')
            read(INTRO)
            return
        if INTRO in body(xdo):
            return
        _, g = frame(xdo)
        xdo('mousemove', str(g['X']+g['WIDTH']-70),str(g['Y']+105),'click','1')
        xdo('key', 'Home', 'Return')
        if INTRO not in body(xdo):
            xdo('mousemove',str(g['X']+g['WIDTH']-70),str(g['Y']+105),'click','1')
            xdo('key','End','Return')
        read(INTRO)
    def upgrade():
        nonlocal modern
        modern = workspace(archive)
        shutil.copyfile(archive, project / 'Perch.zip')
        install(archive, config / 'plugins', run, xdo, screen, wait_for, upgrade=True)
        restart()
        verify_install(archive, config / 'plugins')
    if legacy:
        shot('03-before-upgrade')
        upgrade()
        assert saved_choice(config) is None and saved == history()
        editor_action(True, 'upgrade-zh', False)
        choose_review()
    def narrow(lang, prefix=None):
        window, wide = frame(xdo)
        xdo('windowsize','--sync',window,'1040','680')
        xdo('key','ctrl+alt+shift+F9')
        read(INTRO)
        expected = 'Java 代码块 2' if lang == 'zh' else 'Java block 2'
        text = body(xdo)
        assert expected in text and NOTE in text and imported_question in text
        xdo('key','ctrl+End')
        prefix = prefix or lang
        shot(prefix+'-narrow')
        copies = copy_blocks(run, xdo, wait_for, screenshots, prefix+'-copy', reactivate=True)
        assert len(copies) == 2
        xdo('windowsize','--sync',window,str(wide['WIDTH']),str(wide['HEIGHT']))
        return copies
    picker_results = {}
    def check_list(language):
        if check_picker:
            if modern:
                from workspace_test import verify_workspace
                version = plugin_version(archive if language.endswith('-upgraded') or legacy else first_archive)
                picker_results[language] = verify_workspace(
                    run, xdo, wait_for, original, ptr, language, shot,
                    check_digest=tuple(map(int, version.split('.'))) >= (0, 1, 62))
            else:
                picker_results[language] = check_questions(run, xdo, wait_for, original.parent.name, MOCK_ID, language, shot)
    check_list('zh')
    chinese_copies = narrow('zh')
    action(xdo, 'settings')
    wait_for(lambda: dialog(xdo, 'Settings'), 30, 'CodePerch settings did not open')
    wait_for(lambda: locate(run,'界面语言',(300,40,1100,795)), 30, 'Language selector missing')
    shot('04-language-settings')
    # 由原生组合框选 English，Apply 将设置写入插件自己的配置。
    selector = locate(run,'简体中文',(300,40,1100,480))
    if not selector:
        # 宿主窗口背景会干扰整屏 OCR。围绕已显示的设置标签再次识别同一选项。
        anchor = locate(run,'界面语言',(300,40,1100,795))
        assert anchor, 'Language field label missing'
        lx, ly = map(int, anchor)
        area = (lx-35,ly-30,380,65)
        selector = locate(run,'简体中文',area)
        (run/'settings-ocr-area.json').write_text(json.dumps({'area':area,'labelPoint':selector}))
    assert selector, 'Chinese selection missing'
    cx,cy = map(int,selector)
    choices = (cx-65,cy-24,250,182)
    xdo('mousemove',*selector,'click','1')
    click_label(run,xdo,wait_for,'English',choices)
    wait_for(lambda: 'revert changes' in screen().lower(),25,'Preference not changed in Settings')
    settings = xdo('search','--onlyvisible','--name','^Settings( – order-review)?$').splitlines()[-1]
    geo = dict(line.split('=',1) for line in xdo('getwindowgeometry','--shell',settings).splitlines())
    sx,sy,sw,sh = (int(geo[n]) for n in ('X','Y','WIDTH','HEIGHT'))
    # 原生设置底栏只含 OK、Cancel 和 Apply，按窗口位置限定识别区域。
    bottom = (sx+sw//2, sy+sh-76, sw//2, 76)
    if not click_text(run,xdo,'OK',region=bottom):
        # 两版英文沙箱均以蓝色显示默认 OK 按钮。只在设置底栏查找其填充区域。
        bx,by,bw,bh = bottom
        pixels = subprocess.check_output(['import','-window','root','-crop',f'{bw}x{bh}+{bx}+{by}',
                                          '+repage','-depth','8','rgb:-'])
        points = [(i//3 % bw, i//3//bw) for i in range(0,len(pixels),3)
                  if pixels[i+2] > 150 and pixels[i+2]-pixels[i] > 75 and pixels[i+2]-pixels[i+1] > 30]
        assert len(points) > 250, 'Default Settings button missing'
        xdo('mousemove',str(bx+sum(x for x,y in points)//len(points)),
            str(by+sum(y for x,y in points)//len(points)),'click','1')
    wait_for(lambda: not dialog(xdo,'Settings'),20,'Settings did not close')
    xdo('key','ctrl+s')
    wait_for(lambda: saved_choice(config) == 'en',35,'Applied preference was not persisted')
    restart()
    editor_action(False, '05-en', False, check_settings=previous != '0.1.58')
    choose_review()
    check_list('en')
    english_copies = narrow('en')
    assert chinese_copies == english_copies and history() == saved
    if previous in ('0.1.58', '0.1.60', '0.1.61'):
        shot('06-before-preferred-upgrade')
        upgrade()
        assert saved_choice(config) == 'en' and saved == history()
        editor_action(False, '07-en-upgrade', False)
        choose_review()
        check_list('en-upgraded')
        assert narrow('en', 'upgraded-en') == english_copies and history() == saved
    assert host_language(config).lower().startswith('en') and saved_choice(config) == 'en'
    assert not (run / 'focus-logging.properties').exists()
    return {'firstUse':empty,'englishIDE':True,'pluginPreferenceAfterRestart':'en',
            'upgradeFrom':first_archive.name if previous else None, 'previousVersion':previous, 'historyFiles':saved,
            'sourceSha256':source_hash,'sourceClipboardSha256':hashlib.sha256(CODE.encode()).hexdigest(),
            'codeBlockSha256':english_copies, 'screens':screenshots,
            **({'savedQuestionPicker': picker_results} if check_picker else {})}
