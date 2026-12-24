'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../../main/assets');
const workspace = path.resolve(__dirname, '../../../../..');
const captureSource = fs.readFileSync(path.join(assets, 'school-catalog/capture.js'), 'utf8');
const hostSource = fs.readFileSync(path.join(workspace, 'app/src/main/assets/runtime/script_host.js'), 'utf8');
const target = 'https://school.example.test/classes';
const semesterOne = '2026-2027-1';
const semesterTwo = '2026-2027-2';

/** 只替代平台 DOM 查询和可见性，执行 App 随包的完整提取器。 */
function element(name, text, props = {}) {
    return {
        nodeType: 1, tagName: name.toUpperCase(), localName: name, classList: [], hidden: false,
        textContent: text, innerText: text, getClientRects: () => [{}], getAttribute: () => null,
        querySelector: () => null, querySelectorAll: () => [],
        childNodes: [{ nodeType: 3, textContent: text }],
        ...props,
    };
}

function capture({ chosen, caption, json, title = '', provider = 'ZF', contentType }) {
    const courseRow = element('tr', '', { childNodes: [element('td', '第一学期旧课段')] });
    const tbody = element('tbody', '', { childNodes: [courseRow] });
    const captionNode = caption === undefined ? null : element('caption', caption);
    const table = element('table', '', {
        id: 'kbtable', caption: captionNode, childNodes: captionNode ? [captionNode, tbody] : [tbody],
    });
    const first = json === undefined ? table : element('pre', JSON.stringify(json));
    const select = chosen ? element('select', '', { selectedOptions: [element('option', chosen)] }) : null;
    const document = {
        readyState: 'complete', title, contentType: contentType ?? (json === undefined ? 'text/html' : 'application/json'),
        body: { firstElementChild: first, children: [first] },
        querySelector: () => null,
        querySelectorAll: (selector) => {
            if (selector === 'table') return json === undefined ? [table] : [];
            return selector.startsWith('select#xnxq') && select ? [select] : [];
        },
    };
    const window = {};
    window.top = window;
    const source = `JSON.stringify((${captureSource})(target, provider, 250000))`;
    return JSON.parse(vm.runInNewContext(source, {
        document, window, target, provider,
        location: { origin: 'https://school.example.test', pathname: '/classes', protocol: 'https:' },
        getComputedStyle: () => ({ display: 'block', visibility: 'visible' }),
    }, { timeout: 2_000 }));
}

test('同 URL 下拉和表 caption 已切换但 tbody 仍旧时要求文件导入', () => {
    assert.deepEqual(capture({ chosen: semesterTwo, title: semesterTwo, caption: semesterTwo }), {
        error: 'semester_unverified',
    });
    assert.deepEqual(capture({ chosen: semesterTwo, title: semesterTwo, caption: semesterOne }), {
        error: 'semester_unverified',
    });
    assert.deepEqual(capture({ chosen: semesterTwo, title: semesterTwo }), { error: 'semester_unverified' });
});

test('强智仅接受和 data 来自同一 JSON 正文的学期', () => {
    const data = [{ row: 1, col: 2, text: '合成课程' }];
    const page = { chosen: semesterTwo, title: semesterTwo, provider: 'QIANGZHI' };
    assert.deepEqual(capture({ ...page, json: { data } }), { error: 'semester_unverified' });
    assert.deepEqual(capture({ ...page, json: { term: semesterOne, data } }), { error: 'semester_mismatch' });
    assert.deepEqual(capture({ ...page, contentType: 'text/html', json: { term: semesterTwo, data } }), {
        error: 'semester_unverified',
    });
    const verified = capture({ ...page, json: { term: semesterTwo, data } });
    assert.equal(verified.target, target);
    assert.equal(verified.kind, 'qiangzhi_grid_json');
    assert.equal(verified.contentTerm, semesterTwo);
    assert.deepEqual(JSON.parse(verified.input), { data });
    assert.deepEqual(capture({ ...page, contentType: 'text/plain', json: { term: semesterTwo, data } }), verified);
});

test('APK 共用工具可作为系统发布的本地依赖运行', () => {
    const trusted = fs.readFileSync(path.join(assets, 'parsers/common_parser_utils.js'), 'utf8');
    const weeks = vm.runInNewContext(trusted + '\nJSON.stringify(parseWeeks("1-6周(双周)"))', {}, { timeout: 2_000 });
    assert.deepEqual(JSON.parse(weeks), [2, 4, 6]);
});

/** 三个内置 parser 共享同槽夹具，教师、地点各自变化，另含一个同位置带噪声的重复。 */
const rows = [
    ['合成甲', '东校区 同名楼101'],
    ['合成乙', '东校区 同名楼101'],
    ['合成甲', '西校区 同名楼101'],
    ['合成甲', '东校区   同名楼101 学分:2'],
];
const blocks = rows.map(([teacher, location]) =>
    '<div class="timetable_con"><div class="title">合成同槽</div>' +
    '<span title="教师"></span><font>' + teacher + '</font>' +
    '<span title="上课地点"></span><font>' + location + '</font>' +
    '<span title="节/周"></span><font>(1-2节) 1-9周</font></div>',
).join('');
const grid = '<table><tr><td id="1-1">' + blocks + '</td></tr></table>';
const list = '<table><tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th><th>教师</th><th>地点</th></tr>' +
    rows.map(([teacher, location]) => '<tr><td>合成同槽</td><td>星期一</td><td>1-9周</td><td>1-2节</td>' +
        '<td>' + teacher + '</td><td>' + location + '</td></tr>').join('') + '</table>';

for (const [parser, html] of [['zhengfang.js', grid], ['qiangzhi.js', grid], ['kingosoft.js', list]]) {
    test(parser + ' 目录入口保留真实教师或校区冲突，并对同一地点去噪去重', () => {
        const scripts = ['common_parser_utils.js', 'catalog_kingosoft_campus.js', parser];
        const source = [hostSource, ...scripts.map(file => fs.readFileSync(path.join(assets, 'parsers', file), 'utf8')),
            '__dawnHost.begin(globalThis, html, {targetType:"parser"}); __dawnHost.resultJson();'].join('\n');
        const result = JSON.parse(vm.runInNewContext(source, { html }, { timeout: 2_000 }));
        assert.equal(result.errorCode, 'duplicate_ratio_high');
        assert.deepEqual(JSON.parse(result.raw).map(course => [course.teacher, course.position]), rows.slice(0, 3));
    });
}
