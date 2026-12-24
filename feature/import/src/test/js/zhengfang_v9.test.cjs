'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../../main/assets');
const root = path.resolve(__dirname, '../../../../..');
const read = (file) => fs.readFileSync(path.join(assets, file), 'utf8');
const captureSource = read('zhengfang_v9_capture.js');
const entrySource = read('zhengfang_v9_entry.js');
const origin = 'https://fixture.example.test';
const mobilePath = '/jwglxt/kbcx/fixture.html';
const pcPath = '/kbcx/xskbcx_cxXskbcxIndex.html';
const termOne = '2026-2027-1';
const termTwo = '2026-2027-2';

/** 提供提取器使用的少量 DOM 方法。真实布局和异步导航另有 Android WebView 夹具。 */
function node(tagName, value = '', options = {}) {
    const result = {
        nodeType: 1, tagName, id: '', hidden: false, children: [], rowSpan: 1, colSpan: 1,
        getAttribute: () => null,
        getClientRects() { return this.hidden ? [] : [{ width: 100, height: 20 }]; },
        hasAttribute(key) { return this.getAttribute(key) !== null; },
        querySelectorAll(selector) { return this.select?.[selector] ?? []; },
        querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; },
        closest(selector) { return this.matches?.[selector] ?? null; },
        contains(other) { return other === this || this.childNodes.some(child => child === other || child.contains?.(other)); },
        get textContent() { return this.childNodes.map(child => child.data ?? child.textContent).join(''); },
        ...options,
    };
    const childText = { nodeType: 3, data: value, length: value.length };
    result.childNodes = [...(value ? [childText] : []), ...result.children];
    result.childElementCount = result.children.length;
    result.classList = { contains: token => (result.getAttribute('class') ?? '').split(' ').includes(token) };
    for (const child of result.childNodes) child.parentElement = result;
    result.children.forEach((child, index) => {
        child.previousElementSibling ??= result.children[index - 1] ?? null;
        child.nextElementSibling ??= result.children[index + 1] ?? null;
    });
    return result;
}

function tr(...cells) {
    return node('TR', '', { cells, children: cells });
}

function table(...rows) {
    const body = node('TBODY', '', { children: rows });
    return node('TABLE', '', { rows, tBodies: [body], children: [body], parentElement: node('DIV') });
}

function list({ heading = `${termOne} 个人课表 全学期`, term = termOne, span = '1-8周(单)，10周',
    secondRow = null } = {}) {
    const cols = ['课程名称', '星期', '周次', '节次', '学年学期', '教师', '教室'];
    const rows = [tr(node('TD', heading, { colSpan: cols.length })), tr(...cols.map(label => node('TH', label))),
        tr(...['示例甲', '星期一', span, '1-2节', term, '示例师', '示例室'].map(label => node('TD', label)))];
    if (secondRow) rows.push(secondRow);
    return table(...rows);
}

function fixture({ result, legacy = false, pc = false, weekly = false, password = false, selected = '1', loading = false,
    filter = null, dto = null, heading = `${termOne} 个人课表 全学期`, paginated = false } = {}) {
    const elements = {};
    if (selected || legacy) {
        const label = (value) => pc ? node('SELECT', '', { selectedOptions: [node('OPTION', value, { label: value })] }) : node('DIV', value);
        elements.xnm = label(selected ? '2026-2027' : '');
        elements.xqm = label(selected);
    }
    if (pc) {
        if (result) elements.kbgrid_table_0 = result;
        elements.kcmc = filter;
    } else {
        const block = dto && node('SCRIPT', '', { textContent: JSON.stringify(dto) });
        const title = dto && node('H2', heading);
        const container = node('DIV', '', { select: {
            table: result ? [result] : [],
            ':scope > script[type="application/json"]': dto ? [block] : [],
            ':scope > h1, :scope > h2, :scope > h3, :scope > [role="heading"]': dto ? [title] : [],
        }, children: dto ? [title, block] : [] });
        if (legacy) {
            elements.table1 = container;
            elements.kcmc = filter;
        } else {
            elements.app = node('DIV');
            elements.coursesTable = container;
            elements.tab1 = node('DIV', '', { select: {
                '.weui_navbar_item[value="1"]': [node('A', '周课表')],
                '.weui_navbar_item[value="2"]': [node('A', '学期课表')],
            } });
            elements.zcview = node('FORM', '', { hidden: !weekly });
        }
    }
    return {
        getElementById: (id) => elements[id] ?? null,
        readyState: loading ? 'loading' : 'complete',
        querySelectorAll(selector) {
            if (password && selector === 'input[type=password]') return [node('INPUT')];
            if (paginated && selector.includes('.pagination')) return [node('NAV')];
            return [];
        },
        createTreeWalker(element, _, filter) {
            const texts = [];
            function visit(current) {
                for (const child of current.childNodes ?? []) {
                    const action = filter.acceptNode(child);
                    if (action === 1) texts.push(child);
                    if (action !== 2) visit(child);
                }
            }
            visit(element);
            let index = 0;
            return { nextNode: () => texts[index++] ?? null };
        },
    };
}

function capture(document, { pathname = mobilePath, protocol = 'https:', childFrame = false, school = false,
    pageOrigin = origin, target = pageOrigin + pathname, limit = 250000, sameOrigin = true,
    desktopReview = false, mobileReview = false, search = '', nonce = '', mobileAction, runtime = {} } = {}) {
    const { window = {}, ...browser } = runtime;
    window.top = childFrame ? {} : window;
    return JSON.parse(vm.runInNewContext(`JSON.stringify((${captureSource})(target, school, limit, nonce, sameOrigin,
        desktopReview, mobileReview, mobileAction))`, {
        document, window, target, school, limit, nonce, sameOrigin, desktopReview, mobileReview, mobileAction,
        URL, URLSearchParams, AbortController, TextDecoder,
        location: { origin: pageOrigin, pathname, protocol, search, href: target + search },
        getComputedStyle: (element) => ({ opacity: '1', visibility: 'visible', display: 'block', ...element.style }),
        MutationObserver: class {
            observe() {}
            takeRecords() { return document.records.splice(0); }
        },
        ...browser,
    }, { timeout: 2_000 }));
}

const taishanReview = { pageOrigin: 'https://jw.tskjxy.edu.cn', mobileReview: true,
    pathname: '/jwglxt/kbcx/xskbcxMobile_cxXskbcxIndex.html' };
const taishanShort = { ...taishanReview, mobileReview: false,
    pathname: '/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html' };

// 用合成字段还原旧页的跨节占位、五项详情和关闭的查询面板。
function taishanLegacyFixture({ weekly = false, commonWeek = false, semesterChecked = false,
    semesterDefault = false, captionLabel = '' } = {}) {
    const grid = fixture({ legacy: true });
    const element = (tagName, value, attrs, options = {}) => node(tagName, value, {
        getAttribute: key => attrs[key] ?? null, ...options,
    });
    const expected = [], blocks = [];
    const anchors = weekly ? [[5, 3], [7, 2]] : [[1, 1], [1, 3], [1, 6], [1, 7, 8], [3, 3], [3, 6],
        [5, 1], [5, 2], [5, 3], [5, 4, 2, 2], [7, 2], [7, 5], [9, 1, 2, 2], [9, 2], [9, 3, 2, 2]];
    const lesson = (day, start, span) => {
        const index = expected.length + 1;
        const [label, weeks] = weekly || commonWeek ? ['第 1 周', '1'] :
            index > 1 ? ['3-6周(双)', '4,6'] : captionLabel ? ['1-5周(单)', '1,3,5'] : ['第 1 周', '1'];
        const fields = [`合成课程${index}`, '合成班级隐私标记', '合成教室', '合成教师', label];
        const rows = fields.map(value => tr(node('TD', '', { children: [element('P', value, { class: 'weui-grid__label' })] })));
        const body = node('TBODY', '', { rows, children: rows });
        const detail = node('TABLE', '', { rows, tBodies: [body], children: [body] });
        const block = element('DIV', '', { class: 'lesson' }, { children: [detail] });
        blocks.push(block);
        expected.push({ kcmc: fields[0], xqj: day, zcd: weeks,
            jcs: Array.from({ length: span }, (_, offset) => start + offset).join(','), xm: fields[3], cdmc: fields[2] });
        return block;
    };
    const cover = new Map();
    const head = tr(node('TD'), ...[...'一二三四五六日'].map(day => node('TD', `周${day}`)));
    const cells = [];
    const rows = [head, ...Array.from({ length: 10 }, (_, offset) => {
        const section = offset + 1;
        const clock = String(7 + section).padStart(2, '0');
        const axis = node('TD', String(section), { children: [node('BR')] });
        axis.childNodes.push({ nodeType: 3, data: `${clock}:00:00`, length: 8, parentElement: axis });
        const slots = Array.from({ length: 7 }, (_, index) => {
            const day = index + 1;
            const previous = cover.get(day);
            const continued = previous && previous.end >= section;
            const anchor = anchors.find(([start, weekday]) => start === section && weekday === day);
            const span = anchor?.[2] || (anchor ? 2 : 1);
            if (anchor) cover.set(day, { start: section, end: section + span - 1 });
            const cell = element('TD', '', { data: String(continued ? previous.start : section) }, {
                id: `td_${day}-${section}`, rowSpan: span, hidden: Boolean(continued),
                children: Array.from({ length: anchor ? anchor[3] || 1 : 0 }, () => lesson(day, section, span)),
            });
            cells.push(cell);
            return cell;
        });
        return tr(axis, ...slots);
    })];
    const body = node('TBODY', '', { id: 'table_tb', rows, children: rows });
    const caption = captionLabel ? node('CAPTION', captionLabel) : null;
    const result = node('TABLE', '', { id: 'myTab', rows, caption, tBodies: [body], children: caption ? [caption, body] : [body] });
    const radios = ['1', '2'].map((value, index) => node('INPUT', '', { value,
        checked: index === Number(semesterChecked || semesterDefault), defaultChecked: index === Number(semesterDefault),
    }));
    const radioItems = radios.map((radio, index) => node('DIV', '', { children: [
        node('LABEL', index ? '学期课表' : '周次课表'), radio,
    ] }));
    const xnm = node('DIV', '2026-2027'), xqm = node('DIV', '1');
    const query = node('DIV', '', { style: { display: 'none' }, children: [xnm, xqm, ...radioItems] });
    const zs = node('DIV', '第 1 周');
    const period = node('FORM', '', { style: { display: weekly ? 'block' : 'none' }, children: [zs] });
    const host = node('DIV', '', { children: [period] });
    const wrap = node('DIV', '', { children: [result] });
    const scroll = node('DIV', '', { children: [wrap] });
    const container = node('DIV', '', { children: [host, query, scroll] });
    const table1 = grid.getElementById('table1');
    const byId = { xnm, xqm, zs, zcview: period, 'dx-block': host, 'cx-block': query,
        table1, myTab: result, table_tb: body };
    grid.getElementById = id => byId[id] ?? null;
    grid.querySelectorAll = selector => {
        if (selector === 'input[type="radio"][name="radio1"]') return radios;
        if (grid.hasFilter && selector.includes('input#kcmc')) return [node('INPUT')];
        if (grid.hasPager && selector.includes('.pagination')) return [node('NAV')];
        return [];
    };
    grid.records = [];
    grid.documentElement = node('HTML', '', { children: [container] });
    grid.addEventListener = () => {};
    for (const [watched, watchedNode] of [['#myTab', result], ['#zcview', period], ['#xqm', xqm]]) {
        watchedNode.closest = selector => selector.includes(watched) ? watchedNode : null;
    }
    return { grid, result, body, period, xqm, cells, blocks, expected };
}

function taishanCompactFixture(weekly) {
    const document = fixture();
    const get = document.getElementById;
    const tab = (week) => node('A', week ? '周课表' : '学期课表', { getAttribute: key => ({
        class: `weui_navbar_item${week === weekly ? ' bg_blue' : ''}`, value: week ? '1' : '2',
    })[key] ?? null });
    const tabs = [tab(true), tab(false)];
    get('tab1').select = { '.weui_navbar_item': tabs, '.weui_navbar_item[value="1"]': [tabs[0]] };
    const spans = Array.from({ length: weekly ? 2 : 18 }, () => node('SPAN', '合成课程', { children: [node('BR')] }));
    const weekHeader = weekly ? [node('DIV')] : [];
    const result = node('DIV', '', {
        children: [...weekHeader, node('DIV', '', { children: spans })],
        select: { '.Courses-content span.course-hasContent': spans, '.rq-head': weekHeader },
    });
    document.getElementById = id => id === 'coursesTable' ? result : get(id);
    get('zcview').hidden = !weekly;
    return document;
}

const mobileQueryUrl = 'https://jw.tskjxy.edu.cn/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151';
const mobileKey = '__dawnZf_00000000-0000-4000-8000-000000000001';
const mobileQuery = { action: 'query', key: mobileKey, term: termOne };
const mobileQueryMode = { ...taishanShort, mobileReview: true, nonce: 'fixture-query', mobileAction: mobileQuery };

function modernQueryFixture(locations = ['合成室甲', '合成室乙']) {
    const document = taishanCompactFixture(false);
    const lookup = document.getElementById;
    const element = (tag, label, attrs = {}, children = []) => node(tag, label, {
        getAttribute: key => attrs[key] ?? null, children,
    });
    const term = element('DIV', '', {}, [lookup('xnm'), lookup('xqm')]);
    term.hidden = true;
    const blocks = locations.map((room, index) => {
        const card = element('SPAN', '合成课', {
            class: 'course-hasContent', 'data-qsj': '1', 'data-k-index': String(index),
        }, [element('BR', '')]);
        card.childNodes.push({ nodeType: 3, data: room, length: room.length, parentElement: card });
        return card;
    });
    const weekdays = element('DIV', '', {}, [...'一二三四五六日'].map(day => element('DIV', `周${day}`)));
    const body = element('DIV', '', {}, Array.from({ length: 10 }, (_, row) => element('UL', '',
        { class: `stage_${row + 1}` }, Array.from({ length: 7 }, (_, day) => element('LI', '', {},
            row === 0 && day === 0 ? blocks : [])))));
    const wrapper = element('DIV', '', {}, [weekdays, body]);
    wrapper.select = { ':scope > .Courses-head': [weekdays], ':scope > .Courses-content': [body] };
    const table = element('DIV', '', {}, [wrapper]);
    table.select = { '.Courses-content span.course-hasContent': blocks, 'span.course-hasContent': blocks };
    const app = element('DIV', '');
    const ids = { app, 'cx-block': term, coursesTable: table, courseWrapper: wrapper };
    document.getElementById = id => ids[id] ?? lookup(id);
    document.documentElement = element('HTML', '', {}, [lookup('tab1'), lookup('zcview'), term, table, app]);
    document.records = [];
    document.addEventListener = () => {};
    for (const target of [lookup('xqm'), table, ...blocks]) {
        target.closest = selector => selector.includes('#coursesTable') ? target : null;
    }
    const dto = {
        xkkg: true,
        jfckbkg: true,
        xsxx: { XNM: 2026, XQM: '3', XNMC: '2026—2027学年', XQMMC: '第一学期', XM: '合成隐私哨兵' },
        xskbsfxstkzt: '1',
        kbList: locations.map((room, index) => ({
            kcmc: '合成课', xqj: '1', zcd: index ? '3-6周(双)' : '1-5周(单)', jcs: index ? '1-3节' : '1-2节',
            xqmc: '合成校区', cdmc: room, xm: '合成教师', jxbsftkbj: index,
        })),
    };
    return { document, dto, blocks, term };
}

function mockMobileBrowser(payload, options = {}) {
    const calls = [], timers = new Map(), listeners = {};
    const bytes = Buffer.from(typeof payload === 'string' ? payload : JSON.stringify(payload));
    let cancelledReads = 0;
    const runtime = {
        window: { addEventListener(type, listener) { listeners[type] = listener; } },
        setTimeout(callback, delay) {
            timers.set(callback, delay);
            return callback;
        },
        clearTimeout(timer) { timers.delete(timer); },
        async fetch(url, init) {
            calls.push({ url, init });
            if (options.pending) return new Promise(() => {});
            const chunks = [bytes.subarray(0, 21), bytes.subarray(21)];
            return {
                ok: !options.status, status: options.status ?? 200, url: options.url ?? url,
                redirected: options.redirected ?? false,
                body: { getReader: () => ({
                    async read() { return chunks.length ? { value: chunks.shift() } : { done: true }; },
                    async cancel() { cancelledReads++; },
                    releaseLock() {},
                }) },
            };
        },
    };
    return { runtime, calls, timers, listeners, cancelledReads: () => cancelledReads };
}

async function waitMobileResult(runtime, key = mobileKey) {
    await new Promise(resolve => setImmediate(resolve));
    return JSON.parse(JSON.stringify(runtime.window[key].result));
}

test('新版单次同源查询交叉校验同名同格课程，复核只返回快照且不重查', async () => {
    const { document, dto } = modernQueryFixture();
    dto.kbList.reverse();
    const { runtime, calls } = mockMobileBrowser(dto);
    const options = { ...mobileQueryMode, runtime, search: '?ignored=1' };
    assert.deepEqual(capture(document, { ...options, mobileAction: undefined }), { error: 'mobile_details_required' });
    assert.equal(calls.length, 0);
    assert.equal(capture(document, options), true);
    const attempt = runtime.window[mobileKey];
    assert.equal(attempt.result, null);
    assert.equal(typeof attempt.cancel, 'function');
    assert.deepEqual(capture(document, options), { error: 'schedule_pending' });
    const [{ url, init }] = calls;
    assert.equal(url, mobileQueryUrl);
    assert.deepEqual([init.method, init.mode, init.credentials, init.redirect, init.cache, init.referrerPolicy],
        ['POST', 'same-origin', 'same-origin', 'error', 'no-store', 'no-referrer']);
    assert.deepEqual(Object.fromEntries(init.body), {
        xnm: '2026', xqm: '3', kzlx: 'ck', xsdm: '', kclbdm: '', kclxdm: '',
    });
    const result = await waitMobileResult(runtime);
    assert.equal(result.kind, 'zhengfang_v9_mobile_review');
    assert.equal(result.contentTerm, termOne);
    assert.deepEqual(JSON.parse(result.input).kbList, [
        { kcmc: '【调】合成课', xqj: 1, zcd: '4,6', jcs: '1,2,3', xm: '合成教师', cdmc: '合成校区 合成室乙' },
        { kcmc: '合成课', xqj: 1, zcd: '1,3,5', jcs: '1,2', xm: '合成教师', cdmc: '合成校区 合成室甲' },
    ]);
    assert.ok(!JSON.stringify(result).includes('合成隐私哨兵'));
    attempt.dispose();
    assert.equal(attempt.result, null);
    assert.ok(!(mobileKey in runtime.window));
    const check = capture(document, { ...options, nonce: 'fixture-check', mobileAction: { action: 'check' } });
    assert.deepEqual(check, {
        target: result.target, mainFrame: true, kind: 'zhengfang_v9_mobile_snapshot',
        contentTerm: result.contentTerm, revision: result.revision,
    });
    assert.deepEqual(capture(document, options), { error: 'schedule_pending' });
    assert.equal(calls.length, 1);
});

test('通用查询用当前页面学期选项发请求，回执仍须由响应证明', async () => {
    const { document, dto } = modernQueryFixture();
    const label = document.getElementById('xqm').childNodes[0];
    label.data = '第二学期';
    label.length = label.data.length;
    dto.xsxx = { XNMC: '2026-2027', XQMMC: '第二学期' };
    dto.xnm = '2026';
    dto.xqm = '12';
    const { runtime, calls } = mockMobileBrowser(dto);
    assert.equal(capture(document, { ...mobileQueryMode, runtime, mobileAction: { ...mobileQuery, term: '' } }), true);
    assert.equal(calls[0].init.body.get('xqm'), '12');
    assert.equal((await waitMobileResult(runtime)).contentTerm, termTwo);
});

test('新版查询仅在授权的精确主帧与完整学期网格启动', () => {
    const { document, dto, blocks, term } = modernQueryFixture();
    const { runtime, calls } = mockMobileBrowser(dto);
    const options = { ...mobileQueryMode, runtime };
    for (const override of [{ childFrame: true }, { protocol: 'http:' }, { sameOrigin: false }, { mobileReview: false },
        { mobileAction: { ...mobileQuery, key: '__dawnZf_invalid' } }]) {
        assert.deepEqual(capture(document, { ...options, ...override }), { error: 'entry_mismatch' });
    }
    const foreign = capture(document, { ...options, pageOrigin: origin });
    assert.deepEqual(foreign, { error: 'unrecognized_page' });
    assert.deepEqual(capture(taishanCompactFixture(true), options), { error: 'week_scope_unverified' });
    assert.deepEqual(capture(document, { ...options, mobileAction: { ...mobileQuery, term: termTwo } }),
        { error: 'semester_mismatch' });
    term.hidden = false;
    assert.deepEqual(capture(document, options), { error: 'schedule_pending' });
    term.hidden = true;
    blocks[1].hidden = true;
    assert.deepEqual(capture(document, options), { error: 'incomplete_schedule' });
    assert.equal(calls.length, 0);
});

test('新版拒绝冲突学期、部分响应、错误起节和近似地点', async () => {
    const cases = [
        ['semester_mismatch', dto => { dto.xsxx.XQM = 12; }],
        ['semester_unverified', dto => { dto.xsxx = {}; }],
        ['semester_mismatch', dto => { dto.kbList[0].term = termTwo; }],
        ['incomplete_schedule', dto => { dto.hasMore = true; }],
        ['mobile_grid_mismatch', dto => { dto.kbList.pop(); }],
        ['mobile_grid_mismatch', dto => { dto.kbList[1] = dto.kbList[0]; }],
        ['mobile_grid_mismatch', dto => { dto.kbList[0].cdmc += '附加'; }],
        ['mobile_grid_mismatch', dto => { dto.kbList[0].jcs = '2-3'; }],
        ['incomplete_schedule', dto => { dto.kbList[0].zcd = '待定'; }],
    ];
    for (const [error, change] of cases) {
        const { document, dto } = modernQueryFixture();
        change(dto);
        const { runtime } = mockMobileBrowser(dto);
        assert.equal(capture(document, { ...mobileQueryMode, runtime }), true);
        assert.deepEqual(await waitMobileResult(runtime), { error });
    }
});

test('新版只接受两个校方查课表开关都明确放行', async () => {
    for (const value of [true, 1, 'true', '1']) {
        const { document, dto } = modernQueryFixture();
        dto.xkkg = dto.jfckbkg = value;
        const { runtime } = mockMobileBrowser(dto);
        assert.equal(capture(document, { ...mobileQueryMode, runtime }), true);
        assert.equal((await waitMobileResult(runtime)).kind, 'zhengfang_v9_mobile_review');
    }
    for (const field of ['xkkg', 'jfckbkg']) {
        for (const value of [undefined, null, false, 0, '0', 'false', 'unexpected']) {
            const { document, dto } = modernQueryFixture();
            if (value === undefined) delete dto[field];
            else dto[field] = value;
            const { runtime } = mockMobileBrowser(dto);
            assert.equal(capture(document, { ...mobileQueryMode, runtime }), true);
            assert.deepEqual(await waitMobileResult(runtime), { error: 'mobile_query_failed' });
        }
    }
});

test('新版同格同名的简称与带校区地点可重配，结果与响应顺序无关', async () => {
    for (const reverse of [false, true]) {
        for (const matches of [true, false]) {
            const { document, dto } = modernQueryFixture(['101', '东区 101']);
            Object.assign(dto.kbList[0], { xqmc: '东区', cdmc: '101' });
            Object.assign(dto.kbList[1], { xqmc: '西区', cdmc: matches ? '101' : '102' });
            if (reverse) dto.kbList.reverse();
            const { runtime } = mockMobileBrowser(dto);
            assert.equal(capture(document, { ...mobileQueryMode, runtime }), true);
            const result = await waitMobileResult(runtime);
            if (matches) {
                assert.deepEqual(JSON.parse(result.input).kbList.map(row => row.cdmc).sort(), ['东区 101', '西区 101']);
            } else {
                assert.deepEqual(result, { error: 'mobile_grid_mismatch' });
            }
        }
    }
});

test('新版回包地点已带准确的校区前缀时可匹配手机简称，近似前缀不可剥除', async () => {
    for (const reverse of [false, true]) {
        for (const [room, matches] of [
            ['东区 101', true],
            ['东区101', false],
            ['东区二 101', false],
            ['西区 101', false],
            ['其他 东区 101', false],
        ]) {
            const { document, dto } = modernQueryFixture(matches ? ['101', '东区 101'] : ['101', '合成独立室']);
            Object.assign(dto.kbList[0], { xqmc: '东区', cdmc: room });
            Object.assign(dto.kbList[1], { xqmc: '西区', cdmc: matches ? '西区 101' : '合成独立室' });
            if (reverse) dto.kbList.reverse();
            const { runtime, calls } = mockMobileBrowser(dto);
            assert.equal(capture(document, { ...mobileQueryMode, runtime }), true);
            const result = await waitMobileResult(runtime);
            if (matches) {
                assert.equal(result.kind, 'zhengfang_v9_mobile_review');
                assert.deepEqual(JSON.parse(result.input).kbList.map(row => row.cdmc).sort(), ['东区 101', '西区 101']);
            } else {
                assert.deepEqual(result, { error: 'mobile_grid_mismatch' });
            }
            assert.equal(calls.length, 1);
        }
    }
});

test('新版查询取消、超限与过期只返回固定错误', async () => {
    for (const [payload, response, limit, error] of [
        ['<input type="password">', {}, 250000, 'login_required'],
        ['合成失败内容', {}, 250000, 'mobile_query_failed'],
        ['{}', { status: 401 }, 250000, 'login_required'],
        ['{}', { redirected: true }, 250000, 'mobile_query_failed'],
        ['{}', { url: origin }, 250000, 'mobile_query_failed'],
        ['x'.repeat(9001), {}, 9000, 'capture_too_large'],
    ]) {
        const { document } = modernQueryFixture();
        const { runtime, cancelledReads } = mockMobileBrowser(payload, response);
        assert.equal(capture(document, { ...mobileQueryMode, runtime, limit }), true);
        assert.deepEqual(await waitMobileResult(runtime), { error });
        if (error === 'capture_too_large') assert.equal(cancelledReads(), 1);
    }
    for (const [error, stop] of [
        ['mobile_query_failed', ({ timers }) => {
            const [timeout] = [...timers].find(([, delay]) => delay === 7500);
            timeout();
        }],
        ['mobile_query_failed', ({ runtime }) => runtime.window[mobileKey].cancel()],
    ]) {
        const { document, dto } = modernQueryFixture();
        const browser = mockMobileBrowser(dto, { pending: true });
        assert.equal(capture(document, { ...mobileQueryMode, runtime: browser.runtime }), true);
        stop(browser);
        assert.deepEqual(await waitMobileResult(browser.runtime), { error });
        assert.equal(browser.calls[0].init.signal.aborted, true);
        assert.deepEqual([...browser.timers.values()], [9000]);
        browser.runtime.window[mobileKey].dispose();
        assert.equal(browser.timers.size, 0);
    }
});

test('新版未消费回执在同文档跳转、主文档离开和到期时删除，旧键不可重用', async () => {
    for (const event of ['hashchange', 'popstate', 'pagehide', 'expiry']) {
        for (const pending of [true, false]) {
            const { document, dto } = modernQueryFixture();
            const browser = mockMobileBrowser(dto, { pending });
            const options = { ...mobileQueryMode, runtime: browser.runtime };
            assert.equal(capture(document, options), true);
            const attempt = browser.runtime.window[mobileKey];
            if (!pending) assert.equal((await waitMobileResult(browser.runtime)).kind, 'zhengfang_v9_mobile_review');
            if (event === 'expiry') {
                const [expire] = [...browser.timers].find(([, delay]) => delay === 9000);
                expire();
            } else {
                browser.listeners[event]();
            }
            assert.ok(!(mobileKey in browser.runtime.window));
            assert.equal(attempt.result, null);
            assert.equal(browser.calls[0].init.signal.aborted, true);
            assert.equal(browser.timers.size, 0);
            assert.deepEqual(capture(document, options), { error: 'schedule_pending' });
            assert.equal(browser.calls.length, 1);
        }
    }
});

test('新版课堂网格或学期往返变更使在途查询和旧快照失效', async () => {
    const { document, dto, blocks } = modernQueryFixture();
    const browser = mockMobileBrowser(dto, { pending: true });
    const options = { ...mobileQueryMode, runtime: browser.runtime };
    const check = { ...options, mobileAction: { action: 'check' } };
    assert.equal(capture(document, options), true);
    const before = capture(document, check);
    for (const target of [document.getElementById('xqm'), blocks[1]]) {
        document.records.push({ type: 'attributes', target }, { type: 'attributes', target });
        const after = capture(document, check);
        assert.equal(after.contentTerm, before.contentTerm);
        assert.notEqual(after.revision, before.revision);
    }
    assert.deepEqual(await waitMobileResult(browser.runtime), { error: 'mobile_grid_mismatch' });
    assert.equal(browser.calls[0].init.signal.aborted, true);
    assert.equal(browser.calls.length, 1);
});

test('新版换代取消旧句柄且各次查询只发一次', async () => {
    for (const pending of [true, false]) {
        const { document, dto } = modernQueryFixture();
        const response = { pending };
        const { runtime, calls, timers } = mockMobileBrowser(dto, response);
        const options = { ...mobileQueryMode, runtime };
        const nextKey = '__dawnZf_00000000-0000-4000-8000-000000000002';
        assert.equal(capture(document, options), true);
        const oldAttempt = runtime.window[mobileKey];
        assert.equal(calls.length, 1);
        if (pending) assert.equal(oldAttempt.result, null);
        else assert.equal((await waitMobileResult(runtime)).kind, 'zhengfang_v9_mobile_review');

        response.pending = false;
        assert.equal(capture(document, { ...options, mobileAction: { ...mobileQuery, key: nextKey } }), true);
        const nextAttempt = runtime.window[nextKey];
        assert.ok(!(mobileKey in runtime.window));
        assert.equal(oldAttempt.result, null);
        assert.equal(calls[0].init.signal.aborted, true);
        assert.notEqual(nextAttempt, oldAttempt);
        assert.equal(nextAttempt.result, null);
        assert.equal(calls[1].init.signal.aborted, false);
        assert.equal(capture(document, options).error, 'schedule_pending');
        assert.equal((await waitMobileResult(runtime, nextKey)).kind, 'zhengfang_v9_mobile_review');
        assert.equal(calls.length, 2);
        nextAttempt.dispose();
        assert.ok(!(nextKey in runtime.window));
        assert.equal(nextAttempt.result, null);
        assert.equal(timers.size, 0);
    }
});

test('泰山旧版学期网格采集 18 个课段，候选学期必须走移动复核且回执不含班级', () => {
    const { grid, expected } = taishanLegacyFixture();
    const receipt = capture(grid, { ...taishanReview, nonce: 'fixture-nonce' });
    assert.equal(receipt.kind, 'zhengfang_v9_mobile_review');
    assert.equal(receipt.contentTerm, termOne);
    assert.equal(receipt.mainFrame, true);
    assert.equal(receipt.target, taishanReview.pageOrigin + taishanReview.pathname);
    assert.equal(expected.length, 18);
    assert.deepEqual(JSON.parse(receipt.input), { kbList: expected });
    assert.ok(!receipt.input.includes('合成班级隐私标记'));
    assert.deepEqual(capture(grid, { ...taishanReview, nonce: 'fixture-nonce' }), receipt);
    assert.deepEqual(capture(grid, { ...taishanReview, mobileReview: false }), { error: 'unrecognized_page' });
    assert.deepEqual(capture(grid, { ...taishanReview, sameOrigin: false }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(grid, { ...taishanReview, protocol: 'http:' }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(grid, { ...taishanReview, childFrame: true }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(grid, { ...taishanReview, pageOrigin: origin }), { error: 'semester_unverified' });
    assert.deepEqual(capture(grid, { ...taishanReview, pathname: `/prefix${taishanReview.pathname}` }), { error: 'schedule_pending' });
    assert.equal(capture(fixture({ legacy: true, result: list() }), { ...taishanReview, pageOrigin: origin }).kind, 'zhengfang_v9');
});

test('泰山旧版精确路由仍接受单独的严格正文，拒绝与专用网格并存的正文', () => {
    const strict = fixture({ legacy: true, result: list() });
    for (const mobileReview of [false, true]) {
        const receipt = capture(strict, { ...taishanReview, mobileReview });
        assert.equal(receipt.kind, 'zhengfang_v9');
        assert.equal(receipt.contentTerm, termOne);
        assert.equal(JSON.parse(receipt.input).kbList.length, 1);
    }
    const mismatch = fixture({ legacy: true, result: list({ term: termTwo }) });
    assert.deepEqual(capture(mismatch, taishanReview), { error: 'semester_mismatch' });

    const { grid } = taishanLegacyFixture();
    const strictTable = list();
    const competingBody = node('DIV', '', { children: [strictTable], select: { table: [strictTable] } });
    const lookup = grid.getElementById;
    grid.getElementById = id => id === 'table1' ? competingBody : lookup(id);
    assert.deepEqual(capture(grid, taishanReview), { error: 'unrecognized_page' });
});

test('通用旧版同源个人学期网格复用五行详情、跨节占位和移动复核', () => {
    const options = { ...taishanReview, pageOrigin: origin, nonce: 'fixture-legacy-generic' };
    const { grid, expected, blocks, result, xqm } = taishanLegacyFixture({ captionLabel: `${termOne} 个人学期课表` });
    const detailRows = blocks[0].children[0].rows;
    detailRows[1].hidden = true;
    const receipt = capture(grid, options);
    assert.equal(receipt.kind, 'zhengfang_v9_mobile_review');
    assert.equal(receipt.contentTerm, termOne);
    assert.deepEqual(JSON.parse(receipt.input), { kbList: expected });
    assert.deepEqual(parseWithBundledZhengfang(receipt.input), expected.map(course => ({
        name: course.kcmc, day: course.xqj, weeks: course.zcd.split(',').map(Number),
        sections: course.jcs.split(',').map(Number), position: course.cdmc, teacher: course.xm,
    })));
    assert.doesNotMatch(JSON.stringify(receipt), /合成班级隐私标记/);
    xqm.childNodes[0].data = '2';
    assert.deepEqual(capture(grid, options), { error: 'semester_mismatch' });
    xqm.childNodes[0].data = '';
    assert.equal(capture(grid, options).contentTerm, termOne);
    xqm.childNodes[0].data = '1';
    assert.deepEqual(capture(grid, { ...options, sameOrigin: false }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(grid, { ...options, pathname: mobilePath }), { error: 'schedule_pending' });
    assert.deepEqual(capture(grid, { ...options, pathname: '/jwglxt/kbcx/xskbcxMobile_cxQtkbView.html' }),
        { error: 'other_schedule' });
    assert.deepEqual(capture(taishanLegacyFixture().grid, options), { error: 'semester_unverified' });
    assert.deepEqual(capture(taishanLegacyFixture({ captionLabel: `${termOne} 班级课表 全学期` }).grid, options),
        { error: 'unrecognized_page' });
    assert.deepEqual(capture(taishanLegacyFixture({ captionLabel: `${termOne} 个人学期课表`, weekly: true }).grid, options),
        { error: 'week_scope_unverified' });
    result.getAttribute = key => key === 'aria-rowcount' ? '12' : null;
    assert.deepEqual(capture(grid, options), { error: 'incomplete_schedule' });
    result.getAttribute = () => null;
    detailRows[4].hidden = true;
    assert.deepEqual(capture(grid, options), { error: 'incomplete_schedule' });
});

test('旧新版周视图拒绝，只有泰山精确新版学期网格显示课程明细提示', () => {
    assert.deepEqual(capture(taishanLegacyFixture({ weekly: true }).grid, taishanReview), { error: 'week_scope_unverified' });
    assert.deepEqual(capture(taishanLegacyFixture({ commonWeek: true }).grid, taishanReview), { error: 'week_scope_unverified' });
    assert.deepEqual(capture(taishanLegacyFixture({ commonWeek: true, semesterDefault: true }).grid, taishanReview),
        { error: 'week_scope_unverified' });
    assert.equal(capture(taishanLegacyFixture({ commonWeek: true, semesterChecked: true }).grid, taishanReview).kind,
        'zhengfang_v9_mobile_review');
    assert.deepEqual(capture(taishanCompactFixture(true), taishanShort), { error: 'week_scope_unverified' });
    const weekly = taishanCompactFixture(true);
    weekly.getElementById('zcview').hidden = true;
    assert.deepEqual(capture(weekly, taishanShort), { error: 'week_scope_unverified' });
    assert.deepEqual(capture(taishanCompactFixture(false), taishanShort), { error: 'mobile_details_required' });
    assert.deepEqual(capture(taishanCompactFixture(false), { ...taishanShort, pageOrigin: origin }), { error: 'unrecognized_page' });
    assert.deepEqual(capture(taishanCompactFixture(false), { ...taishanShort, pathname: `/prefix${taishanShort.pathname}` }),
        { error: 'unrecognized_page' });
    assert.equal(capture(fixture({ result: list() }), taishanShort).kind, 'zhengfang_v9');
});

test('泰山旧页拒绝缺行、重叠格、无效周次、隐藏课程、额外内容、分页和筛选', () => {
    const cases = [
        [({ body }) => body.rows.pop(), 'incomplete_schedule'],
        [({ cells }) => { cells[0].rowSpan = 13; }, 'incomplete_schedule'],
        [({ cells }) => { cells[0].id = 'td_2-1'; }, 'incomplete_schedule'],
        [({ cells }) => { cells[7].getAttribute = () => '2'; }, 'incomplete_schedule'],
        [({ cells }) => cells[7].children.push(node('DIV')), 'incomplete_schedule'],
        [({ blocks }) => { blocks[0].hidden = true; }, 'incomplete_schedule'],
        [({ blocks }) => { blocks[0].children[0].tBodies[0].rows[4].cells[0].children[0].childNodes[0].data = '第 0 周'; },
            'incomplete_schedule'],
        [({ result }) => { result.select = { 'a, button, [role="button"]': [node('A', '显示更多')] }; }, 'incomplete_schedule'],
        [({ grid }) => { grid.hasPager = true; }, 'incomplete_schedule'],
        [({ grid }) => { grid.hasFilter = true; }, 'course_filter_active'],
    ];
    for (const [change, error] of cases) {
        const input = taishanLegacyFixture();
        change(input);
        assert.deepEqual(capture(input.grid, taishanReview), { error });
    }
});

test('泰山旧版同页往返切换周面板、学期或课表正文会使旧移动回执失效', () => {
    const { grid, period, xqm, result } = taishanLegacyFixture();
    const options = { ...taishanReview, nonce: 'fixture-nonce' };
    const before = capture(grid, options);
    assert.equal(before.kind, 'zhengfang_v9_mobile_review');
    period.style.display = 'block';
    grid.records.push({ type: 'attributes', attributeName: 'style', target: period });
    assert.deepEqual(capture(grid, options), { error: 'week_scope_unverified' });
    period.style.display = 'none';
    grid.records.push({ type: 'attributes', attributeName: 'style', target: period });
    const afterMode = capture(grid, options);
    assert.equal(afterMode.input, before.input);
    assert.notEqual(afterMode.revision, before.revision);
    const part = xqm.childNodes[0];
    part.data = '2';
    grid.records.push({ type: 'characterData', target: part });
    const changedSelection = capture(grid, options);
    assert.equal(changedSelection.kind, 'zhengfang_v9_mobile_review');
    assert.equal(changedSelection.contentTerm, termTwo);
    assert.equal(changedSelection.input, before.input);
    assert.notEqual(changedSelection.revision, afterMode.revision);
    part.data = '1';
    grid.records.push({ type: 'characterData', target: part });
    const afterTerm = capture(grid, options);
    assert.equal(afterTerm.kind, 'zhengfang_v9_mobile_review');
    assert.equal(afterTerm.contentTerm, termOne);
    assert.equal(afterTerm.input, before.input);
    assert.notEqual(afterTerm.revision, afterMode.revision);
    grid.records.push({ type: 'childList', target: result, addedNodes: [], removedNodes: [] });
    const afterGrid = capture(grid, options);
    assert.equal(afterGrid.input, before.input);
    assert.notEqual(afterGrid.revision, afterTerm.revision);
});

function parseWithBundledZhengfang(input) {
    const host = fs.readFileSync(path.join(root, 'app/src/main/assets/runtime/script_host.js'), 'utf8');
    const source = [host, read('parsers/common_parser_utils.js'), read('parsers/catalog_kingosoft_campus.js'),
        read('parsers/zhengfang.js'),
        '__dawnHost.begin(globalThis, input, {targetType:"parser"}); __dawnHost.resultJson();'].join('\n');
    const execution = JSON.parse(vm.runInNewContext(source, { input }, { timeout: 2_000 }));
    assert.equal(execution.ok, true);
    assert.equal(execution.errorCode, '');
    return JSON.parse(execution.raw);
}

test('新版以正文中的学期和周次产生既有 ZF 解析器输入', () => {
    const reply = capture(fixture({ result: list() }));
    assert.equal(reply.kind, 'zhengfang_v9');
    assert.equal(reply.target, origin + mobilePath);
    assert.equal(reply.contentTerm, termOne);
    assert.deepEqual(parseWithBundledZhengfang(reply.input), [{ name: '示例甲', day: 1, weeks: [1, 3, 5, 7, 10], sections: [1, 2],
        position: '示例室', teacher: '示例师' }]);
});

test('新版多组 tbody 拒绝明示日期或周次范围冲突，逐课学期和节次仍须完整', () => {
    const [title, header, first] = list({ span: '1-5周(单)' }).rows;
    const second = tr(...['示例乙', '星期一', '2-6周(双)', '1-2节', termOne, '示例师乙', '示例室乙']
        .map(label => node('TD', label)));
    const caption = node('CAPTION', title.cells[0].textContent);
    const head = node('THEAD', '', { rows: [header], children: [header] });
    const bodies = [first, second].map(lesson => node('TBODY', '', { rows: [lesson], children: [lesson] }));
    const result = node('TABLE', '', { caption, tHead: head, tBodies: bodies, rows: [header, first, second],
        children: [caption, head, ...bodies] });
    const document = fixture({ result });
    const receipt = capture(document);
    assert.equal(receipt.contentTerm, termOne);
    assert.deepEqual(parseWithBundledZhengfang(receipt.input), [
        { name: '示例甲', day: 1, weeks: [1, 3, 5], sections: [1, 2], position: '示例室', teacher: '示例师' },
        { name: '示例乙', day: 1, weeks: [2, 4, 6], sections: [1, 2], position: '示例室乙', teacher: '示例师乙' },
    ]);
    const heading = caption.childNodes[0];
    heading.data = '2026-2027学年第1学期 个人学期课表';
    assert.equal(capture(document).input, receipt.input);
    heading.data += ' 生成于 2026-09-14';
    assert.equal(capture(document).input, receipt.input);
    for (const range of ['2026-09-14 至 10-12', '2026年9月14日—10月12日',
        '2026-09-14 至 2026-10-12', '2026年9月14日—2026年10月12日', '第3-7周', '第3周']) {
        heading.data = `${termOne} 个人学期课表 全学期 ${range}`;
        assert.deepEqual(capture(document), { error: 'week_scope_unverified' }, range);
    }
    heading.data = title.cells[0].textContent;
    second.cells[4].childNodes[0].data = termTwo;
    assert.deepEqual(capture(document), { error: 'semester_mismatch' });
    second.cells[4].childNodes[0].data = termOne;
    second.cells[2].hidden = true;
    assert.deepEqual(capture(document), { error: 'incomplete_schedule' });
});

test('学期正文中被 CSS 隐藏的第二门课程拒绝整张表', () => {
    const hiddenLesson = tr(...['合成乙', '星期二', '2-4周', '3-4节', termOne, '', ''].map(label => node('TD', label)));
    hiddenLesson.style = { display: 'none' };
    assert.equal(capture(fixture({ result: list({ secondRow: hiddenLesson }) })).error, 'incomplete_schedule');
});

function desktop(heading, courseTerm, selected = '1', { inline = false, filter = null, hideCourse = false } = {}) {
    const timeValue = '(1-2节)3-4周';
    const timing = node('SPAN', '', { nextElementSibling: node('FONT', timeValue), getAttribute: () => '节/周' });
    const teacher = node('SPAN', '', { nextElementSibling: node('FONT', '示例师'), getAttribute: () => '教师 ' });
    const name = node('SPAN', '示例乙', { getAttribute: key => key === 'class' ? 'title' : null });
    const block = node('DIV', courseTerm, {
        hidden: hideCourse,
        children: [name, ...(inline ? [node('SPAN', timeValue)] : [])],
        select: { 'span[title]': inline ? [teacher] : [timing, teacher], '.title': [name] },
    });
    const slot = node('TD', '', { id: '1-1', children: [block], select: { 'div.timetable_con': [block] } });
    const grid = table(tr(node('TD', heading, { colSpan: 8 })), tr(slot));
    grid.id = 'kbgrid_table_0';
    block.matches = { table: grid };
    return fixture({ pc: true, result: grid, selected, filter });
}

test('已核实个人学期的同源电脑版可识别随包解析支持的明文时段', () => {
    const result = desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true });
    const options = { pathname: pcPath, school: true, desktopReview: true };
    const reply = capture(result, options);
    assert.equal(reply.kind, 'zhengfang_v9_desktop_review');
    assert.deepEqual(parseWithBundledZhengfang(reply.input), [{ name: '示例乙', day: 1, weeks: [3, 4], sections: [1, 2],
        position: '', teacher: '示例师' }]);
    assert.equal(capture(result, { ...options, desktopReview: false }).error, 'desktop_unverified');
    assert.equal(capture(result, { ...options, sameOrigin: false }).error, 'entry_mismatch');
    assert.equal(capture(desktop(`${termOne} 个人课表 本周`, termOne, '1', { inline: true }), options).error,
        'week_scope_unverified');
    assert.equal(capture(desktop(`${termTwo} 个人课表 全学期`, termOne, '2', { inline: true }), options).error,
        'semester_mismatch');
    assert.equal(capture(desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true, filter: node('INPUT') }),
        options).error, 'course_filter_active');
    assert.equal(capture(desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true, hideCourse: true }),
        options).error, 'incomplete_schedule');
    assert.equal(capture(desktop(`${termOne} 教师课表 全学期`, termOne, '1', { inline: true }), options).error,
        'unrecognized_page');
});

/** 合成电脑版网格。日期轴、跨行节次和格内课程的坐标可各自变动。 */
function desktopReviewFixture({ split = true, external = false, picker = '', displayed = '1', selected = '1',
    title = '合成学生的课表', term = '2026-2027学年第1学期', courseTerm = '', invalidTiming = false, wrongSlot = false,
    hideCourse = false, pager = '', weekly = false, filter = false, unknownCell = false, hiddenPager = false,
    truncated = false, singlePeriods = false, positional = false, nestedTerm = false, studentLabel = true,
    queryHeading = false, searchHeader = false, archive = false, supplement = '', unmerged = false, occupied = false,
    sidebarLink = false, emptyStudent = false, headerCourseFilter = false, adjusted = false } = {}) {
    const element = (tag, value, attrs = {}, options = {}) =>
        node(tag, value, { getAttribute: key => attrs[key] ?? null, ...options });
    const field = (label, value) => {
        const icon = element('SPAN', '', { title: label }, {
            children: [node('FONT', '', { children: [node('SPAN')] })],
        });
        const font = node('FONT', value);
        return { icon, container: node('P', '', { children: [icon, font] }) };
    };
    const course = (name, weeks, room, teacher, term, hidden, start = 1, end = 2, adjacentAdjustment = false) => {
        const font = node('FONT', name);
        const title = element('SPAN', '★', { class: 'title' }, {
            children: [...(adjacentAdjustment ? [node('SPAN', '【调】')] : []), font], select: { font: [font] },
        });
        const timing = `${invalidTiming ? '(未知节)' : `(${start}${start === end ? '' : '-' + end}节)`} ${weeks}`;
        const fields = [field('节/周', timing), field('上课地点', room), field('教师 ', teacher)];
        const plain = values => {
            const fonts = values.map(value => node('FONT', value));
            return node('P', '', { children: fonts, select: { ':scope > font': fonts } });
        };
        return element('DIV', nestedTerm ? '' : term, { class: 'timetable_con text-left' }, { hidden,
            children: [title, ...(nestedTerm && term ? [node('SPAN', term)] : []),
                ...(positional ? [plain(['', timing]), plain(['夹具身份']), plain(['夹具账号'])] : fields.map(field => field.container))],
            select: {
                '.title': [title], 'span[title]': positional ? [] : fields.map(field => field.icon),
            } });
    };
    const courses = [course(' 示例甲 ◆', '1-5周（单）', '东校区 示例室', '示例师甲', '', false),
        course('示例乙', '2-4周', '示例室乙', '示例师乙', courseTerm, hideCourse)];
    const opening = [...courses];
    const days = Array.from({ length: 7 }, () => node('TD'));
    days[0] = node('TD', '', { children: [node('DIV', '\u00a0', { hidden: true })] });
    days[1] = node('TD', '', { id: wrongSlot ? '3-1' : '2-1', rowSpan: unmerged ? 1 : 2,
        children: [opening[0], node('HR'), opening[1]], select: { 'div.timetable_con': opening } });
    if (unknownCell) days[3] = node('TD', '未识别课程');
    const separate = unmerged || singlePeriods;
    const first = tr(node('TH', '上午', { rowSpan: 2 }),
        node('TH', separate ? '第1节' : '第1-2节', { rowSpan: separate ? 1 : 2 }), ...days);
    const nextDays = Array.from({ length: unmerged ? 7 : 6 }, () => node('TD'));
    if (unmerged) {
        const ongoing = course('示例丙◇', '7周', '示例室丙', '示例师丙', '', false, 2, 2);
        courses.push(ongoing);
        nextDays[1] = node('TD', '', { id: '2-2' });
        nextDays[occupied ? 1 : 4] = node('TD', '', { id: occupied ? '2-2' : '5-2',
            children: [ongoing], select: { 'div.timetable_con': [ongoing] } });
    }
    const second = tr(...(separate ? [node('TH', '第2节')] : []), ...nextDays);
    const header = tr(...[archive ? '时间段' : '时间', '节次', '星期一', '周二', '周三', '周四', '周五', '周六', '周日']
        .map(value => node('TH', '', { children: [node('SPAN', value)] })));
    const legend = tr(node('TH', truncated ? '仅显示 2 门课程' : '图例：◆ 理论 ★ 实践 ◇ 选修', { colSpan: 9 }));
    const idText = emptyStudent ? '学号： 学院：夹具院系' : studentLabel ? '学号：夹具身份 学院：夹具院系' : '';
    const archiveTitle = node('DIV', title, { children: [node('H6', term), node('H6', idText)] });
    archiveTitle.childNodes = [archiveTitle.children[0], archiveTitle.childNodes[0], archiveTitle.children[1]];
    const metadata = archive ? tr(node('TD', '', { colSpan: 9, children: [archiveTitle] })) :
        tr(node('TD', term, { colSpan: 2 }), node('TD', title, { colSpan: 4 }), node('TD', idText, { colSpan: 3 }));
    const heading = external ? node('H2', `${term} ${title} 学号：夹具身份 学院：夹具院系`) : null;
    const top = external ? [legend, header] : [metadata, legend, header];
    const head = split ? node('THEAD', '', { children: top }) : null;
    const gridRows = [first, second];
    const archiveExpected = [];
    if (archive) {
        courses.length = 0;
        gridRows.length = 0;
        const coveredUntil = Array(7).fill(0);
        for (let section = 1; section <= 10; section++) {
            const row = [];
            if ([1, 5, 9].includes(section)) row.push(node('TD', section === 1 ? '上午' : section === 5 ? '下午' : '晚上',
                { rowSpan: section === 9 ? 2 : 4 }));
            row.push(node('TD', String(section)));
            for (let day = 1; day <= 7; day++) {
                if (coveredUntil[day - 1] >= section) continue;
                const count = section === 1 && day === 2 || section === 3 && day === 6 ? 2 :
                    ([3, 5, 7].includes(section) && day <= 4 || section === 9 && day <= 3) ? 1 : 0;
                const blocks = [];
                const span = count ? (section === 3 && day === 6 ? 8 : 2) : 1;
                for (let i = 0; i < count; i++) {
                    const index = courses.length;
                    const start = section === 3 && day === 6 && i === 1 ? section + 2 : section;
                    const name = `◆合成◆课程${index % 5}`;
                    const room = `合成教室${index % 3}`;
                    const teacher = '合成任课教师';
                    const block = course(name + (index < 9 ? '◆' : '★'), '1-3周', room, teacher, '', false, start, start + 1);
                    blocks.push(block);
                    courses.push(block);
                    archiveExpected.push({ name, day, weeks: [1, 2, 3], sections: [start, start + 1], position: room, teacher });
                }
                row.push(node('TD', '', { id: `${day}-${section}`, rowSpan: span, children: blocks,
                    select: { 'div.timetable_con': blocks } }));
                coveredUntil[day - 1] = section + span - 1;
            }
            gridRows.push(tr(...row));
        }
    }
    if (adjusted) {
        const sunday = course('合成长课', '9-12周', '合成教室丙', '合成教师丙', '', false, 1, 8);
        const shifted = [course('合成调课', '第8周', '合成教室甲', '合成教师甲', '', false, 5, 6, true),
            course('【调】合成调课', '6-7周', '合成教室乙', '合成教师乙', '', false, 5, 6)];
        courses.splice(0, courses.length, sunday, ...shifted);
        gridRows.length = 0;
        for (let section = 1; section <= 8; section++) {
            const cells = Array.from({ length: 7 }, (_, index) => {
                const day = index + 1;
                const blocks = section === 1 && day === 7 ? [sunday] : section === 5 && day === 2 ? shifted : [];
                return node('TD', '', { id: `${day}-${section}`, children: blocks, select: { 'div.timetable_con': blocks } });
            });
            const time = section === 1 ? [node('TD', '上午', { rowSpan: 4 })] :
                section === 5 ? [node('TD', '下午', { rowSpan: 4 })] : [];
            gridRows.push(tr(...time, node('TD', String(section)), ...cells));
        }
    }
    if (supplement) {
        const notes = { safe: '●合成补录课（共2周）/12-13周/时间待定；合成补录乙(2周)/4-5周/说明;',
            scheduled: '合成补录课(2周)/12-13周/星期三第2节', omitted: '另有 2 门课程', unknown: '未识别的附项' };
        const tail = supplement === 'empty' ? [] : [node('DIV', '', { children: [
            node('SPAN', '其它课程：'), node('SPAN', notes[supplement] || notes.safe, { hidden: supplement === 'hidden' }), node('BR'),
        ] })];
        gridRows.push(tr(node('TD', '', { colSpan: 9, children: tail })));
    }
    const body = node('TBODY', '', { children: [...(split ? [] : top), ...gridRows] });
    const grid = element('TABLE', '', {}, { id: 'kbgrid_table_0', rows: [...top, ...gridRows], tBodies: [body],
        children: [...(head ? [head] : []), body] });
    for (const block of courses) block.matches = { table: grid };
    const pagination = node('NAV', '分页', { hidden: hiddenPager });
    const linkAttributes = { rel: 'next', href: '/fixture-other?pageNo=2' };
    const sideLink = element('A', '下一页', linkAttributes);
    const side = node('ASIDE', '', { children: [sideLink] });
    sideLink.closest = selector => {
        if (selector === 'aside, [role="complementary"]') return side;
        return selector.includes('[rel="next"]') ? sideLink : null;
    };
    node('DIV', '', { children: [...(heading ? [heading] : []), grid, ...(pager === 'near' ? [pagination] : [])] });
    if (pager === 'unrelated') {
        const aside = node('ASIDE', '', { children: [pagination] });
        pagination.matches = { 'aside, [role="complementary"]': aside };
    }
    if (/^(?:BODY|MAIN|FORM)$/.test(pager)) node(pager, '', { children: [grid.parentElement, pagination] });
    const document = fixture({ pc: true, result: grid, filter: filter ? node('INPUT') : null, selected });
    const byId = document.getElementById;
    const elements = { zcview: node('DIV', '', { hidden: !weekly }), kblist_table: node('TABLE', '', { hidden: true }),
        shcPDF: element('BUTTON', '导出', { 'data-type': 'fixture-export-kind' }) };
    for (const [id, label, value, shown] of [['xnm', '2026-2027', '2026', '2026-2027'],
        ['xqm', selected, selected === '1' ? '3' : '12', displayed]]) {
        const select = byId(id);
        select.selectedOptions = [node('OPTION', label, { label, value })];
        select.hidden = Boolean(picker);
        const current = node('SPAN', shown);
        if (picker === 'chosen') {
            const anchor = node('A', '', { children: [current] });
            const control = node('DIV', '', { children: [anchor], select: { ':scope > .chosen-single span': [current] } });
            node('DIV', '', { children: [select, control] });
            elements[id + '_chosen'] = control;
        }
        if (picker === 'bootstrap') {
            const button = node('BUTTON', '', { children: [current], select: { '.filter-option': [current] } });
            element('DIV', '', { class: 'bootstrap-select' }, { children: [select, button], select: {
                [`:scope > button[data-id="${id}"], :scope > button.dropdown-toggle`]: [button],
            } });
        }
    }
    document.getElementById = id => elements[id] ?? byId(id);
    const search = element('INPUT', '', { type: 'search' });
    const pageHeader = node('HEADER', '', { children: [search] });
    search.matches = { 'header, [role="banner"], aside, [role="complementary"]': pageHeader };
    const scopedFilter = element('INPUT', '', { name: 'kcmc' });
    const filterHeader = node('HEADER', '', { children: [scopedFilter] });
    if (headerCourseFilter) {
        const form = node('FORM', '', { children: [filterHeader, byId('xnm'), byId('xqm')] });
        scopedFilter.matches = { 'header, [role="banner"], aside, [role="complementary"]': filterHeader, form };
    }
    const query = node('H1', '个人课表查询');
    const mode = element('BUTTON', '学期课表', { 'aria-pressed': 'true' });
    for (const [watchedNode, marker] of [[query, '.panel-title'], [mode, '[aria-pressed]']]) {
        watchedNode.closest = selector => selector.includes(marker) ? watchedNode : null;
    }
    document.querySelectorAll = selector => {
        if (sidebarLink && selector.includes('[rel="next"]')) return [sideLink];
        if (pager && selector.includes('.pagination')) return [pagination];
        if (headerCourseFilter && selector.includes('input[name="kcmc"]')) return [scopedFilter];
        if (searchHeader && selector.includes('input[type="search"]')) return [search];
        if (queryHeading && selector.includes('.panel-title')) return [query];
        if (selector.includes('[aria-pressed="true"]')) return [mode];
        return [];
    };
    document.records = [];
    document.documentElement = node('HTML');
    document.addEventListener = () => {};
    document.archiveExpected = archiveExpected;
    document.mode = mode;
    document.personalHeading = query;
    document.setNextHref = href => {
        linkAttributes.href = href;
        document.records.push({ type: 'attributes', attributeName: 'href', target: sideLink });
    };
    return document;
}

const reviewOptions = { pathname: '/jwglxt' + pcPath, school: true, desktopReview: true };

test('泰山电脑版主网格零面积外框仅允许完整星期轴复核', () => {
    const options = { ...reviewOptions, pageOrigin: taishanReview.pageOrigin };
    const document = desktopReviewFixture();
    const grid = document.getElementById('kbgrid_table_0');
    const before = capture(document, options);
    assert.equal(before.kind, 'zhengfang_v9_desktop_review');
    assert.equal(before.contentTerm, termOne);
    const originalRects = grid.getClientRects;
    grid.getClientRects = () => [{ width: 0, height: 0 }, { width: 0, height: 0 }];
    const after = capture(document, options);
    assert.equal(after.kind, 'zhengfang_v9_desktop_review');
    assert.equal(after.contentTerm, before.contentTerm);
    assert.deepEqual(JSON.parse(after.input).kbList, JSON.parse(before.input).kbList);

    for (const rects of [[], [{ width: 0, height: 20 }], [{ width: 100, height: 0 }],
        [{ width: 0, height: 0 }, { width: 0, height: 20 }]]) {
        grid.getClientRects = () => rects;
        assert.notEqual(capture(document, options).kind, 'zhengfang_v9_desktop_review');
    }
    let reads = 0;
    grid.getClientRects = () => ++reads <= 4 ? [{ width: 0, height: 0 }] : [];
    assert.deepEqual(capture(document, options), { error: 'incomplete_schedule' });
    assert.equal(reads, 5);
    grid.getClientRects = () => [{ width: 0, height: 0 }];
    for (const [part, style] of [[grid, { display: 'none' }], [grid.parentElement, { opacity: '0' }],
        [grid.parentElement, { clipPath: 'inset(100%)' }]]) {
        part.style = style;
        assert.notEqual(capture(document, options).kind, 'zhengfang_v9_desktop_review');
        part.style = {};
    }
    const row = grid.rows[grid.rows.length - 1];
    row.hidden = true;
    assert.deepEqual(capture(document, options), { error: 'incomplete_schedule' });
    row.hidden = false;
    const cell = grid.rows.flatMap(item => item.cells).find(item => item.id === '2-1');
    cell.hidden = true;
    assert.deepEqual(capture(document, options), { error: 'incomplete_schedule' });
    cell.hidden = false;
    assert.deepEqual(capture(document, { ...options, sameOrigin: false }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(document, { ...options, desktopReview: false }), { error: 'incomplete_schedule' });
    assert.deepEqual(capture(document, reviewOptions), { error: 'incomplete_schedule' });
    assert.deepEqual(capture(document, { ...options, pathname: pcPath }), { error: 'incomplete_schedule' });
    grid.getClientRects = originalRects;
    assert.deepEqual(JSON.parse(capture(document, options).input).kbList, JSON.parse(before.input).kbList);

    for (const [fixtureOptions, error] of [[{ weekly: true }, 'week_scope_unverified'],
        [{ filter: true }, 'course_filter_active'], [{ pager: 'near' }, 'incomplete_schedule'],
        [{ selected: '2' }, 'semester_mismatch'], [{ hideCourse: true }, 'incomplete_schedule']]) {
        const sample = desktopReviewFixture(fixtureOptions);
        sample.getElementById('kbgrid_table_0').getClientRects = () => [{ width: 0, height: 0 }];
        assert.deepEqual(capture(sample, options), { error });
    }
    const strict = desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true });
    assert.equal(capture(strict, options).kind, 'zhengfang_v9_desktop_review');
    strict.getElementById('kbgrid_table_0').getClientRects = () => [{ width: 0, height: 0 }];
    assert.deepEqual(capture(strict, options), { error: 'incomplete_schedule' });
    const otherTable = list();
    otherTable.getClientRects = () => [{ width: 0, height: 0 }];
    assert.deepEqual(capture(fixture({ result: otherTable })), { error: 'incomplete_schedule' });
});

test('正方电脑版多格标题、图例、跨行节次和同格多课只生成本地复核，随包解析器保留实际字段', () => {
    for (const options of [{}, { split: false, picker: 'chosen', singlePeriods: true },
        { external: true, picker: 'bootstrap' }, { queryHeading: true, studentLabel: false },
        { pager: 'unrelated', searchHeader: true }, { pager: 'near', hiddenPager: true }, { supplement: 'empty' }]) {
        const receipt = capture(desktopReviewFixture(options), reviewOptions);
        assert.equal(receipt.kind, 'zhengfang_v9_desktop_review');
        assert.equal(receipt.contentTerm, termOne);
        assert.deepEqual(Object.keys(receipt).sort(), ['contentTerm', 'input', 'kind', 'mainFrame', 'revision', 'target']);
        assert.doesNotMatch(JSON.stringify(receipt), /合成学生|夹具身份|夹具院系|图例|学号|学年|<|★/);
        assert.deepEqual(parseWithBundledZhengfang(receipt.input), [
            { name: '示例甲', day: 2, weeks: [1, 3, 5], sections: [1, 2], position: '东校区 示例室', teacher: '示例师甲' },
            { name: '示例乙', day: 2, weeks: [2, 3, 4], sections: [1, 2], position: '示例室乙', teacher: '示例师乙' },
        ]);
    }
});

test('电脑版行内教师标签的零 client 尺寸不等同于裁剪', () => {
    const document = desktopReviewFixture();
    const reference = capture(document, reviewOptions);
    const grid = document.getElementById('kbgrid_table_0');
    const slot = grid.rows.flatMap(row => row.cells).find(cell => cell.id === '2-1');
    const [course] = slot.querySelectorAll('div.timetable_con');
    const label = course.querySelectorAll('span[title]').find(field => field.getAttribute('title').trim() === '教师');
    label.style = { display: 'inline', content: 'normal', overflowX: 'hidden', overflowY: 'hidden' };
    label.clientWidth = 0;
    label.clientHeight = 0;
    assert.equal(capture(document, reviewOptions).input, reference.input);

    const renderedRects = label.getClientRects;
    label.getClientRects = () => [{ width: 0, height: 20 }];
    assert.deepEqual(capture(document, reviewOptions), { error: 'incomplete_schedule' });
    label.getClientRects = renderedRects;

    const parent = label.parentElement;
    parent.style = { display: 'block', overflowX: 'hidden' };
    parent.clientWidth = 0;
    assert.deepEqual(capture(document, reviewOptions), { error: 'incomplete_schedule' });
});

test('电脑版兼容仍会拒绝学期冲突、非个人、周视图、筛选、真实分页、隐藏课程和异常坐标', () => {
    const scenarios = [
        [{ selected: '2' }, 'semester_mismatch'],
        [{ picker: 'chosen', displayed: '2' }, 'semester_unverified'],
        [{ picker: 'hidden' }, 'semester_unverified'],
        [{ term: '' }, 'semester_unverified'],
        [{ title: '合成学生的课表 2026-2027学年第2学期' }, 'semester_mismatch'],
        [{ courseTerm: termTwo }, 'semester_mismatch'],
        [{ courseTerm: termTwo, nestedTerm: true }, 'semester_mismatch'],
        [{ title: '高等数学的课表', studentLabel: false }, 'unrecognized_page'],
        [{ title: '电子信息一班的课表' }, 'unrecognized_page'],
        [{ title: '教师课表' }, 'unrecognized_page'],
        [{ title: '说明：请打开个人课表' }, 'unrecognized_page'],
        [{ title: '合成学生的课表 第3周' }, 'week_scope_unverified'],
        [{ weekly: true }, 'week_scope_unverified'],
        [{ filter: true }, 'course_filter_active'],
        [{ pager: 'near' }, 'incomplete_schedule'],
        ...['BODY', 'MAIN', 'FORM'].map(pager => [{ pager }, 'incomplete_schedule']),
        [{ truncated: true }, 'incomplete_schedule'],
        ...['scheduled', 'omitted', 'unknown', 'hidden'].map(supplement => [{ supplement }, 'incomplete_schedule']),
        [{ positional: true }, 'desktop_unverified'],
        [{ hideCourse: true }, 'incomplete_schedule'],
        [{ wrongSlot: true }, 'incomplete_schedule'],
        [{ unknownCell: true }, 'incomplete_schedule'],
        [{ invalidTiming: true }, 'incomplete_schedule'],
    ];
    for (const [options, error] of scenarios) {
        assert.deepEqual(capture(desktopReviewFixture(options), reviewOptions), { error }, JSON.stringify(options));
    }
    const document = desktopReviewFixture();
    assert.deepEqual(capture(document, { ...reviewOptions, search: '?pageNo=2' }), { error: 'incomplete_schedule' });
    assert.deepEqual(capture(document, { ...reviewOptions, sameOrigin: false }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(document, { ...reviewOptions, desktopReview: false }), { error: 'incomplete_schedule' });
    assert.deepEqual(capture(document, { ...reviewOptions, pathname: mobilePath }), { error: 'not_applicable' });
});

test('泰山电脑版仅排除同组明确未激活的可见列表', () => {
    const entry = { ...reviewOptions, pageOrigin: taishanReview.pageOrigin };
    const paired = ({ gridClass = 'tab-pane fade active in', listClass = 'tab-pane fade', outside = false,
        expanded = null, gridPressed = null, listPressed = null, duplicate = false,
        document = desktopReviewFixture() } = {}) => {
        const grid = document.getElementById('kbgrid_table_0');
        const list = table(tr(node('TD', '仅备用表显示的合成内容')));
        list.id = 'kblist_table';
        const pane = (id, cls, children) => node('DIV', '', { id, children, getAttribute: key => key === 'class' ? cls : null });
        const gridPane = pane('table1', gridClass, [grid]);
        const listPane = pane('table2', listClass, outside ? [] : [list]);
        pane('', 'tab-content', [gridPane, listPane]);
        if (outside) node('DIV', '', { children: [list] });
        const gridTab = node('BUTTON', '', { getAttribute: key => key === 'aria-pressed' ? gridPressed : null });
        const listState = { 'aria-expanded': expanded, 'aria-pressed': listPressed };
        const listTab = node('BUTTON', '', { getAttribute: key => listState[key] ?? null });
        const lookup = document.getElementById;
        document.getElementById = id => ({ table1: gridPane, table2: listPane, kblist_table: list })[id] ?? lookup(id);
        const query = document.querySelectorAll.bind(document);
        document.querySelectorAll = selector => {
            if (selector === '#table1, #table2, #kbgrid_table_0, #kblist_table') {
                return [gridPane, listPane, grid, list, ...(duplicate ? [node('DIV', '', { id: 'table2' })] : [])];
            }
            if (selector.includes('[data-target="#table1"]')) return [gridTab];
            if (selector.includes('[data-target="#table2"]')) return [listTab];
            return query(selector);
        };
        return document;
    };

    const reference = capture(desktopReviewFixture(), entry);
    const ready = capture(paired(), entry);
    assert.equal(ready.kind, 'zhengfang_v9_desktop_review');
    assert.equal(ready.contentTerm, termOne);
    assert.equal(ready.input, reference.input);
    assert.equal(capture(paired({ gridPressed: 'true', listPressed: 'false' }), entry).input, reference.input);

    for (const layout of [{ listClass: 'tab-pane fade active' },
        { gridClass: 'tab-pane fade', listClass: 'tab-pane active' }, { outside: true },
        { expanded: 'true' }, { duplicate: true }, { listClass: 'tab-pane show' },
        { listPressed: 'true' }, { gridPressed: 'false' }]) {
        assert.deepEqual(capture(paired(layout), entry), { error: 'desktop_unverified' }, JSON.stringify(layout));
    }
    assert.deepEqual(capture(paired(), reviewOptions), { error: 'desktop_unverified' });
    assert.deepEqual(capture(paired(), { ...entry, pathname: pcPath }), { error: 'desktop_unverified' });
    const strict = desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true });
    assert.deepEqual(capture(paired({ document: strict }), entry), { error: 'desktop_unverified' });

    for (const [grid, error] of [[{ emptyStudent: true }, 'unrecognized_page'], [{ weekly: true }, 'week_scope_unverified'],
        [{ selected: '2' }, 'semester_mismatch'], [{ filter: true }, 'course_filter_active'],
        [{ pager: 'near' }, 'incomplete_schedule'], [{ hideCourse: true }, 'incomplete_schedule'],
        [{ wrongSlot: true }, 'incomplete_schedule']]) {
        assert.deepEqual(capture(paired({ document: desktopReviewFixture(grid) }), entry), { error }, JSON.stringify(grid));
    }
});

test('脱敏存档布局保留十九个排课块、同名记录和节次偏移，只排除无时间坐标的其它课程', () => {
    const document = desktopReviewFixture({ archive: true, split: false, picker: 'chosen', supplement: 'safe' });
    const receipt = capture(document, reviewOptions);
    assert.equal(receipt.kind, 'zhengfang_v9_desktop_review');
    assert.equal(receipt.contentTerm, termOne);
    const courses = parseWithBundledZhengfang(receipt.input);
    assert.equal(courses.length, 19);
    assert.equal(new Set(courses.map(course => course.name)).size, 5);
    assert.deepEqual(courses, document.archiveExpected);
    assert.doesNotMatch(receipt.input, /补录|夹具身份|合成学生|★|◆["']/);
});

test('独立的同日空格可以续排明示节次，同日后续格已有课程时拒绝整张表', () => {
    const receipt = capture(desktopReviewFixture({ unmerged: true }), reviewOptions);
    assert.equal(receipt.kind, 'zhengfang_v9_desktop_review');
    assert.deepEqual(parseWithBundledZhengfang(receipt.input).map(course => [course.day, course.sections]),
        [[2, [1, 2]], [2, [1, 2]], [5, [2]]]);
    assert.deepEqual(capture(desktopReviewFixture({ unmerged: true, occupied: true }), reviewOptions),
        { error: 'incomplete_schedule' });
});

test('侧栏同源课表分页使旧回执作废，空学号及同表单的页眉课程筛选均被拒绝', () => {
    const options = { ...reviewOptions, nonce: 'fixture-page-link' };
    const sidebar = desktopReviewFixture({ sidebarLink: true });
    const initial = capture(sidebar, options);
    assert.equal(initial.kind, 'zhengfang_v9_desktop_review');
    sidebar.setNextHref('?pageNo=2');
    assert.deepEqual(capture(sidebar, options), { error: 'incomplete_schedule' });
    sidebar.setNextHref('/fixture-other?pageNo=2');
    const restored = capture(sidebar, options);
    assert.equal(restored.input, initial.input);
    assert.notEqual(restored.revision, initial.revision);

    assert.deepEqual(capture(desktopReviewFixture({ emptyStudent: true }), reviewOptions),
        { error: 'unrecognized_page' });
    assert.equal(capture(desktopReviewFixture({ emptyStudent: true, queryHeading: true }), reviewOptions).kind,
        'zhengfang_v9_desktop_review');
    assert.deepEqual(capture(desktopReviewFixture({ headerCourseFilter: true }), reviewOptions),
        { error: 'course_filter_active' });
    assert.equal(capture(desktopReviewFixture({ searchHeader: true }), reviewOptions).kind,
        'zhengfang_v9_desktop_review');
});

test('正方查询前空壳只返回待查询，仍校验登录、范围和来源', () => {
    function shell({ password = false, nonPersonal = false, missingPane = false } = {}) {
        const document = fixture({ pc: true, password });
        const byId = document.getElementById;
        const select = [byId('xnm'), byId('xqm')];
        select[0].selectedOptions[0].value = '2026';
        select[1].selectedOptions[0].value = '3';
        const pane = className => node('DIV', '', { getAttribute: key => key === 'class' ? className : null });
        const elements = {
            ajaxForm: node('FORM', '', { children: select }),
            table1: pane('tab-pane active'), table2: missingPane ? null : pane('tab-pane'), shcPDF: node('BUTTON'),
        };
        const unrelated = [table(), table()];
        const query = document.querySelectorAll;
        document.getElementById = id => elements[id] ?? byId(id);
        document.querySelectorAll = selector => selector === 'table' ? unrelated :
            selector.includes('.panel-title') ? [node('H4', nonPersonal ? '教师课表查询' : '个人课表查询')] : query(selector);
        return document;
    }
    assert.deepEqual(capture(shell(), reviewOptions), { error: 'schedule_pending' });
    assert.deepEqual(capture(shell({ missingPane: true }), reviewOptions), { error: 'unrecognized_page' });
    assert.deepEqual(capture(shell({ nonPersonal: true }), reviewOptions), { error: 'unrecognized_page' });
    assert.deepEqual(capture(shell({ password: true }), reviewOptions), { error: 'login_required' });
    assert.deepEqual(capture(shell(), { ...reviewOptions, sameOrigin: false }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(shell(), { ...reviewOptions, desktopReview: false }), { error: 'unrecognized_page' });
});

test('同格的两段调课保留调课标记和各自周次，周日单格保留八节', () => {
    const receipt = capture(desktopReviewFixture({ adjusted: true, picker: 'chosen' }), reviewOptions);
    assert.equal(receipt.kind, 'zhengfang_v9_desktop_review');
    assert.deepEqual(parseWithBundledZhengfang(receipt.input).map(course => [course.name, course.day, course.sections, course.weeks]), [
        ['合成长课', 7, [1, 2, 3, 4, 5, 6, 7, 8], [9, 10, 11, 12]],
        ['【调】合成调课', 2, [5, 6], [8]],
        ['【调】合成调课', 2, [5, 6], [6, 7]],
    ]);
});

test('独立周视图控件和个人查询标题仅切换文字也会使原复核回执作废', () => {
    const document = desktopReviewFixture({ queryHeading: true, studentLabel: false });
    const options = { ...reviewOptions, nonce: 'fixture-nonce' };
    const before = capture(document, options);
    assert.equal(before.kind, 'zhengfang_v9_desktop_review');
    assert.deepEqual(capture(document, options), before);
    const write = (element, value) => {
        const target = element.childNodes[0];
        target.data = value;
        target.length = value.length;
        document.records.push({ type: 'characterData', target });
    };
    write(document.mode, '周视图');
    assert.deepEqual(capture(document, options), { error: 'week_scope_unverified' });
    write(document.mode, '学期课表');
    const afterMode = capture(document, options);
    assert.equal(afterMode.input, before.input);
    assert.notEqual(afterMode.revision, before.revision);
    write(document.personalHeading, '教务查询');
    assert.deepEqual(capture(document, options), { error: 'unrecognized_page' });
    write(document.personalHeading, '个人课表查询');
    const afterIdentity = capture(document, options);
    assert.equal(afterIdentity.input, before.input);
    assert.notEqual(afterIdentity.revision, afterMode.revision);
});

test('DOM 或结构化结果标明分页、省略或缺项时不交付任何候选', () => {
    const omitted = tr(node('TD', '查看更多', { colSpan: 7 }));
    assert.equal(capture(fixture({ result: list({ secondRow: omitted }) })).error, 'incomplete_schedule');
    assert.equal(capture(fixture({ result: list(), paginated: true })).error, 'incomplete_schedule');
    const undercount = list();
    undercount.getAttribute = key => key === 'aria-rowcount' ? '4' : null;
    assert.equal(capture(fixture({ result: undercount })).error, 'incomplete_schedule');
    const lesson = { kcmc: '示例甲', xqj: '5', zcd: '2-6周(双)', jcs: '3-4' };
    const dto = { xnm: '2026', xqm: '3', xsxx: {}, kbList: [lesson] };
    for (const metadata of [{ totalCount: 2 }, { totalPages: 2 }, { hasMore: true }, { truncated: true }]) {
        assert.equal(capture(fixture({ dto: { ...dto, ...metadata } })).error, 'incomplete_schedule');
    }
});

test('三种布局均区分旁栏分页与指向当前课表的分页', () => {
    const options = { ...taishanReview, pageOrigin: origin };
    const layouts = [
        [fixture({ result: list() }), {}, 'zhengfang_v9'],
        [taishanLegacyFixture({ captionLabel: `${termOne} 个人学期课表` }).grid, options, 'zhengfang_v9_mobile_review'],
        [desktop(`${termOne} 个人课表 全学期`, termOne, '1', { inline: true }), reviewOptions, 'zhengfang_v9_desktop_review'],
    ];
    for (const [document, entry, kind] of layouts) {
        const sidebar = node('ASIDE');
        let href = '/fixture-other?page=2';
        const next = node('A', '下一页', {
            getAttribute: key => ({ rel: 'next', href })[key] ?? null,
            matches: { 'aside, [role="complementary"]': sidebar },
        });
        const lookup = document.querySelectorAll.bind(document);
        document.querySelectorAll = selector => selector.includes('[rel="next"]') ? [next] : lookup(selector);
        assert.equal(capture(document, entry).kind, kind);
        href = '?page=2';
        assert.deepEqual(capture(document, entry), { error: 'incomplete_schedule' });
        next.hidden = true;
        assert.deepEqual(capture(document, entry), { error: 'incomplete_schedule' });
    }
});

test('手机版旁栏分页和搜索按与课表结果的关联判定', async (suite) => {
    const old = taishanLegacyFixture({ captionLabel: `${termOne} 个人学期课表` });
    const modern = fixture({ result: list() });
    const strict = fixture({ result: list(), legacy: true });
    const oldEntry = { ...taishanReview, pageOrigin: origin };
    const layouts = [
        ['新版 MAIN 面板', modern, modern.getElementById('coursesTable'), {}, 'zhengfang_v9'],
        ['旧版 #myTab 网格', old.grid, old.result, oldEntry, 'zhengfang_v9_mobile_review'],
        ['严格旧版 #table1 正文', strict, strict.getElementById('table1'), oldEntry, 'zhengfang_v9'],
    ];
    for (const [label, document, root, entry, kind] of layouts) await suite.test(label, () => {
        const wrap = root.parentElement || node('MAIN', '', { children: [root] });
        wrap.id = 'fixture-result';
        const sidebarTarget = node('DIV', '', { id: 'announcements' });
        const aside = node('ASIDE');
        const insideSidebar = { 'aside, [role="complementary"]': aside };
        const lookup = document.getElementById;
        document.getElementById = key => key === wrap.id ? wrap : key === sidebarTarget.id ? sidebarTarget : lookup(key);
        const searchAttrs = { type: 'search', 'aria-controls': sidebarTarget.id };
        const search = node('INPUT', '', { getAttribute: key => searchAttrs[key] ?? null, matches: { ...insideSidebar } });
        search.matches['[aria-controls]'] = search;
        const pageAttrs = { 'aria-controls': sidebarTarget.id };
        const button = node('BUTTON', '下一页', { getAttribute: key => pageAttrs[key] ?? null });
        const pager = node('NAV', '', { matches: insideSidebar, children: [button], select: { '[aria-controls]': [button] } });
        const query = document.querySelectorAll.bind(document);
        document.querySelectorAll = selector => selector.includes('.pagination') ? [pager] :
            selector.includes('input[type="search"]') ? [search] : query(selector);
        const independent = capture(document, entry);
        assert.equal(independent.kind, kind, JSON.stringify(independent));

        pageAttrs['aria-controls'] = `${sidebarTarget.id} ${wrap.id}`;
        assert.deepEqual(capture(document, entry), { error: 'incomplete_schedule' });
        pageAttrs['aria-controls'] = sidebarTarget.id;
        searchAttrs['aria-controls'] = wrap.id;
        assert.deepEqual(capture(document, entry), { error: 'course_filter_active' });
        searchAttrs['aria-controls'] = sidebarTarget.id;
        searchAttrs.name = 'kcmc';
        assert.deepEqual(capture(document, entry), { error: 'course_filter_active' });
        delete searchAttrs.name;
        assert.deepEqual(capture(document, { ...entry, search: '?kcmc=' }), { error: 'course_filter_active' });
        assert.equal(capture(document, entry).kind, kind);
    });
});

/** 合成 DTO 只验证随包投影合同。泰山登录后的响应尚无可核对的样本。 */
test('新版结构化正文要求个人范围、独立响应学期和逐课时段，未知字段不进入回执', () => {
    const lesson = { kcmc: '示例甲', xm: '示例师', cdmc: '示例室', xqj: '5', zcd: '2-6周(双)', jcs: '3-4',
        ignored: '示例内部字段' };
    const dto = { xnm: '2026', xqm: '3', xsxx: { testOnly: '示例身份占位' }, kbList: [lesson] };
    const result = capture(fixture({ dto }));
    assert.equal(result.contentTerm, termOne);
    assert.deepEqual(JSON.parse(result.input), { kbList: [{ kcmc: '示例甲', xm: '示例师', cdmc: '示例室',
        xqj: 5, zcd: '2,4,6', jcs: '3,4' }] });
    assert.equal(capture(fixture({ dto: { ...dto, xsxx: null } })).error, 'unrecognized_page');
    assert.equal(capture(fixture({ dto: { ...dto, success: false } })).error, 'unrecognized_page');
    assert.equal(capture(fixture({ dto: { ...dto, kbList: [] } })).error, 'no_courses');
    assert.equal(capture(fixture({ dto: { ...dto, xqm: '12' } })).error, 'semester_mismatch');
    assert.equal(capture(fixture({ dto: { ...dto, xqm: undefined } })).error, 'semester_unverified');
    assert.equal(capture(fixture({ dto: { ...dto, kbList: [{ ...lesson, zcd: '' }] } })).error, 'unrecognized_page');
    assert.equal(capture(fixture({ dto: { ...dto, kbList: [{ ...lesson, xnm: '2026', xqm: '12' }] } })).error,
        'semester_mismatch');
    const multibyte = { ...dto, kbList: [{ ...lesson, kcmc: '课'.repeat(120) }] };
    assert.equal(capture(fixture({ dto: multibyte }),
        { limit: JSON.stringify(multibyte).length + 1 }).error, 'capture_too_large');
    assert.equal(capture(fixture({ dto, heading: `${termOne} 教师课表 全学期` })).error, 'unrecognized_page');
    assert.equal(capture(fixture({ dto }), { sameOrigin: false }).error, 'entry_mismatch');
    assert.equal(capture(fixture({ dto }), { pathname: '/jwglxt/kbcx/xskbcxMobile_cxQtkbView.html' }).error,
        'other_schedule');
});

test('入口回执只给精确同源官网路径代号，移动壳层可选候选，电脑版地址不重复导航', () => {
    const pc = origin + pcPath;
    const path = '/jwglxt/kbcx/xskbcxMobile_fixture.html';
    const document = fixture();
    const window = {};
    window.top = window;
    const sample = (pathname, links = []) => {
        document.links = links.map(href => node('A', '', { href, textContent: '个人课表' }));
        return vm.runInNewContext(`(${entrySource})(origin, pathname)`, {
            document, location: { origin, pathname }, pathname, origin, window, URL,
        });
    };
    assert.equal(sample('/'), 0);
    assert.equal(sample('/', ['https://foreign.example.test' + pcPath]), 0);
    assert.equal(sample('/', [origin + '/kbcx/xskbcxMobile_cxQtkbView.html']), 0);
    assert.equal(sample('/', [pc + '?gnmkdm=N2151&fixture=sample']), 5);
    assert.equal(sample(path), 2);
    assert.equal(sample(path, [pc]), 1);
    assert.equal(sample(pcPath, [pc]), 3);
    assert.equal(sample(pcPath.replace('/kbcx', '/similar'), [pc]), 1);
});

test('泰山目录仅采集有个人学期范围和课段学期证据的电脑版', () => {
    const weakDesktop = desktop(`${termOne} 课表`, '');
    const captureSchool = (document) => capture(document, { pathname: pcPath, school: true });
    assert.equal(captureSchool(weakDesktop).error, 'unrecognized_page');
    assert.equal(captureSchool(desktop(`${termOne} 个人课表`, termOne)).error, 'week_scope_unverified');
    assert.equal(captureSchool(desktop(`${termOne} 个人课表 全学期 第3周`, termOne)).error, 'week_scope_unverified');
    assert.equal(captureSchool(desktop(`${termOne} 专业课表 全学期`, termOne)).error, 'unrecognized_page');
    assert.equal(captureSchool(desktop(`${termOne} 个人课表 全学期`, '')).error, 'semester_unverified');
    assert.equal(captureSchool(desktop(`${termTwo} 个人课表 全学期`, termOne, '2')).error, 'semester_mismatch');
    assert.equal(captureSchool(desktop(`${termOne} 个人课表 全学期`, termOne, '')).error, 'semester_unverified');
    assert.deepEqual(capture(weakDesktop, { pathname: pcPath }), { error: 'not_applicable' });

    const reply = captureSchool(desktop(`${termOne} 个人课表 全学期`, termOne));
    assert.equal(reply.kind, 'zhengfang_v9');
    assert.equal(JSON.parse(reply.input).kbList[0].xm, '示例师');
});

test('旧手机空容器与新版首载都为待确认，旧手机文字明细仍走正方合同', () => {
    assert.deepEqual(capture(fixture({ legacy: true, selected: '1' })), { error: 'schedule_pending' });
    assert.deepEqual(capture(fixture({ selected: '2', loading: true })), { error: 'schedule_pending' });
    assert.deepEqual(capture(fixture()), { error: 'schedule_pending' });
    assert.equal(capture(fixture({ legacy: true, result: list() })).kind, 'zhengfang_v9');
});

test('旧移动筛选仍启用或筛选词清空但正文未刷新时都拒绝采集', () => {
    const filter = node('INPUT', '', { value: '示例过滤' });
    const document = fixture({ legacy: true, result: list(), filter });
    const fallback = { error: 'course_filter_active' };
    assert.deepEqual(capture(document), fallback);
    filter.value = '';
    assert.deepEqual(capture(document), fallback);
    assert.deepEqual(capture(document), fallback);
});

test('真实双标签的结构仅否决周视图，隐藏周控件后仍需正文范围和学期', () => {
    const prior = list({ heading: `${termOne} 个人课表 本周`, span: '3周' });
    assert.deepEqual(capture(fixture({ result: prior, weekly: true })), { error: 'week_scope_unverified' });
    assert.deepEqual(capture(fixture({ result: prior, weekly: false })), { error: 'week_scope_unverified' });
    const changedHeading = list({ heading: `${termTwo} 个人课表 全学期`, term: termOne });
    assert.deepEqual(capture(fixture({ result: changedHeading, selected: '2' })), { error: 'semester_mismatch' });
    assert.deepEqual(capture(fixture({ result: list(), selected: '2' })), { error: 'semester_mismatch' });
    assert.deepEqual(capture(fixture({ result: list(), selected: '' })), { error: 'semester_unverified' });
    assert.equal(capture(fixture({ result: list({ heading: `${termTwo} 个人课表 全学期`, term: termTwo }),
        selected: '2' })).contentTerm, termTwo);
});

test('只接收同源主帧个人课表，范围、字数、登录和非个人页面保持明确回退', () => {
    const document = fixture({ result: list() });
    assert.deepEqual(capture(document, { childFrame: true }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(document, { target: 'https://other.example.test' + mobilePath }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(document, { protocol: 'http:' }), { error: 'entry_mismatch' });
    assert.deepEqual(capture(document, { limit: 25 }), { error: 'capture_too_large' });
    assert.deepEqual(capture(fixture({ password: true })), { error: 'login_required' });
    assert.deepEqual(capture(fixture({ result: list({ heading: `${termOne} 专业课表 全学期` }) })), { error: 'unrecognized_page' });
    assert.deepEqual(capture(fixture({ result: list({ heading: '个人课表 全学期' }) })), { error: 'semester_unverified' });
    assert.deepEqual(capture(fixture({ result: list({ span: '1-54周' }) })), { error: 'unrecognized_page' });
});
