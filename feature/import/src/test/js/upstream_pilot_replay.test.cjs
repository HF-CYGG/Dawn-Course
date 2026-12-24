// 通过本地 Chromium 的真实 HTML DOM 回放合成教务响应。fetch 由内存 fixture 提供。
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {execFileSync} = require('node:child_process');
const {pathToFileURL} = require('node:url');

const root = path.resolve(__dirname, '../..');
const capture = fs.readFileSync(path.join(root, 'main/assets/school-catalog/pilot-capture.js'), 'utf8');
const genericCapture = fs.readFileSync(path.join(root, 'main/assets/school-catalog/generic-capture.js'), 'utf8');
const parserSource = name => fs.readFileSync(path.join(root, '../tools/upstream-pilots', name + '.js'), 'utf8');
const term = '2026-2027-1';
const otherTerm = '2026-2027-2';

const cugOrigin = 'https://jwgl.cug.edu.cn';
const cugIndex = '/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151';
const cugCourses = '/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151';
const cugCalendar = '/jwglxt/kbcx/xskbcxZccx_cxZcByXnxq.html?gnmkdm=N2154';
const cugTerms = '<select id="xnm"><option value="2026">2026</option></select>' +
  '<select id="xqm"><option value="3">1</option><option value="12">2</option></select>';
const cugResponse = {xnm: '2026', xqm: '3', kbList: [
  {kcmc: '离散数学', xm: '甲', xqmc: '南望山', cdmc: '教一楼', jcs: '1-2', xqj: '1', zcd: '1-5周(单),8周', unrelated: 'ignore'},
  {kcmc: '离散数学', xm: '乙', xqmc: '未来城', cdmc: '教二楼', jcs: '1-2', xqj: '1', zcd: '1-5周(单),8周'},
]};
const cugPlan = {
  origin: cugOrigin, kind: 'cug-undergrad', term, year: '2026', semesterCode: '3',
  requests: [
    {id: 'terms', method: 'GET', url: cugIndex},
    {id: 'courses', method: 'POST', url: cugCourses, body: 'xnm=2026&xqm=3&kzlx=ck&xsdm=&kclbdm='},
    {id: 'calendar', method: 'POST', url: cugCalendar, body: 'xnm=2026&xqm=3'},
  ],
};

const mkuOrigin = 'https://jwgl.mku.edu.cn';
const mkuPath = '/jsxsd/xskb/xskb_list.do';
const mkuIndex = mkuPath + '?viweType=0&zc=&cj0701id=';
const mkuGet = mkuIndex + '&xnxq01id=' + term;
const mkuWeeks = '/jsxsd/xskb/jxzlzc_xnxq_ajax?xnxq01id=' + term;
const mkuHome = '/jsxsd/framework/xsMainV.htmlx';
const mkuTerms = `<select id="xnxq01id"><option selected value="${term}">${term}</option>` +
  `<option value="${otherTerm}">${otherTerm}</option></select>`;
const lesson = (name, teacher, time, place) => `<li><span class="qz-hasCourse-title">${name}</span>` +
  `<span class="qz-hasCourse-abbrinfo">老师：${teacher}；时间：${time}；地点：${place}；无关字段：ignore</span></li>`;
const mkuResponse = mkuTerms + `<table data-term="${term}"><tbody>` +
  '<tr><th><span class="index-title">1-2</span>08:00~09:40</th><td rowspan="2" name="kbDataTd"><ul>' +
  lesson('数据库', '甲', '1,3,7周[1-2节]', '实训一') + lesson('数据库', '乙', '1-8双周[1-2节]', '实训二') +
  '</ul></td><td name="kbDataTd"></td></tr>' +
  '<tr><th><span class="index-title">3-4</span>10:00~11:40</th><td name="kbDataTd"><ul>' +
  lesson('网络', '丙', '2,5周[3-4节]', '实训三') + '</ul></td></tr></tbody></table>';
const mkuPlan = {
  origin: mkuOrigin, kind: 'mku-timetable', term,
  requests: [
    {id: 'terms', method: 'GET', url: mkuIndex}, {id: 'courses', method: 'GET', url: mkuGet},
    {id: 'weeks', method: 'GET', url: mkuWeeks}, {id: 'calendar', method: 'GET', url: mkuHome},
  ],
};
const cugReplies = {[cugIndex]: cugTerms, [cugCourses]: JSON.stringify(cugResponse), [cugCalendar]: JSON.stringify([
  {xnm: '2026', xqm: '3', zs: '1', rq: '2026-09-07'},
])};
const mkuReplies = {[mkuIndex]: mkuTerms, [mkuGet]: mkuResponse, [mkuWeeks]: '[{"qszc":1,"jszc":20}]',
  [mkuHome]: `<span id="headerShowTime">${term} 第2周</span>`};

// 在浏览器内使用实际 CSS 可见性和课表 DOM，验证投影可供当前正方脚本消费。
const zfCell = (name, day, section, body) => `<td id="${day}-${section}"><div class="timetable_con">` +
  `<u class="title">${name}</u><span title="节/周">(${section}节) 1-2周</span>${body || ''}</div></td>`;
const zfTable = (name, attrs = '') => `<table ${attrs}><tr>${zfCell(name, 1, 1)}</tr></table>`;
const zfFrame = (name, attrs = '') => `<iframe ${attrs} srcdoc="${zfTable(name).replaceAll('"', '&quot;')}"></iframe>`;
const visibilityPage = `
  <style>
    .hidden-table { visibility: hidden }
    .collapsed-row { visibility: collapse }
    .opaque-parent { opacity: 0 }
    .clipped-parent { clip-path: inset(50%) }
    .scroll-window { height: 50px; overflow: auto }
    .spacer { height: 250px }
  </style>
  ${zfTable('隐藏整表', 'class="hidden-table"')}
  <div class="opaque-parent">${zfTable('祖先透明')}</div>
  <div class="clipped-parent">${zfTable('祖先裁剪')}</div>
  <div style="height:0;overflow:hidden">${zfTable('祖先零盒裁剪')}</div>
  <div aria-hidden="true">${zfTable('祖先语义隐藏')}</div>
  <div class="scroll-window"><table class="kbgrid"><tbody>
    <tr>${zfCell('可见首行', 1, 1, '<span title="教师" style="visibility:hidden">隐藏教师</span>')}</tr>
    <tr class="collapsed-row">${zfCell('折叠行', 2, 2)}</tr>
    <tr style="visibility:hidden">${zfCell('隐藏行', 3, 3)}</tr>
    <tr><td colspan="2" class="spacer"></td></tr>
    <tr>${zfCell('可见后续行', 4, 4)}<td style="opacity:0" rowspan="2">隐藏单元</td></tr>
    <tr>${zfCell('可见末行', 5, 5)}</tr>
  </tbody></table></div>
  ${zfFrame('同源可见框架')}
  ${zfFrame('同源隐藏框架', 'class="hidden-table"')}
  <div class="hidden-table">${zfFrame('显式可见框架', 'style="visibility:visible"')}</div>
  <div class="opaque-parent">${zfFrame('透明祖先框架', 'style="visibility:visible"')}</div>
  <div style="display:none">${zfFrame('无布局祖先框架', 'style="visibility:visible"')}</div>
  <div aria-hidden="true">${zfFrame('语义隐藏祖先框架', 'style="visibility:visible"')}</div>`;

// 浏览器脚本仅在模板里运行采集器，并模拟主帧 URL 与本地 HTTP 响应。
function browserReplay(source, cases, genericSource) {
  const run = new Function('window', 'location', 'fetch', 'document', `return (${source});`);
  async function reply({plan, responses, pageOrigin = plan.origin, redirect = '', navigation = ''}) {
    const target = pageOrigin + '/timetable';
    const location = {origin: pageOrigin, href: target, pathname: '/timetable'};
    const window = {};
    window.top = window;
    const calls = [];
    async function fetch(url, init) {
      const parsed = new URL(url);
      const key = parsed.pathname + parsed.search;
      calls.push({url, method: init.method, body: init.body, credentials: init.credentials, mode: init.mode,
        redirect: init.redirect, cache: init.cache});
      if (key === navigation) location.href += '?changed=1';
      const data = responses[key];
      const response = new Response(typeof data === 'number' ? 'x'.repeat(data) : data, {status: key in responses ? 200 : 403,
        headers: {'Date': 'Mon, 14 Sep 2026 01:00:00 GMT'}});
      Object.defineProperties(response, {url: {value: url}, redirected: {value: key === redirect}});
      return response;
    }
    if (!run(window, location, fetch, document)(plan, target, 'attempt', 250000)) return {calls, result: null};
    for (let count = 0; count < 150 && !window.attempt.result; count++) await new Promise(resolve => setTimeout(resolve, 10));
    return {calls, result: window.attempt.result};
  }
  window.addEventListener('load', async () => {
    const result = {pilot: await Promise.all(cases.map(reply)), generic: globalThis.eval(genericSource)()};
    const bytes = new TextEncoder().encode(JSON.stringify(result));
    document.querySelector('#dawn-replay-result').textContent = btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(''));
  });
}

function parse(name, input) {
  return JSON.parse(vm.runInNewContext(parserSource(name) + '\nJSON.stringify(scheduleHtmlParser(input))', {input}, {timeout: 1000}));
}

/** 同一份生成页面可供 Chromium CLI 和隔离 Playwright 浏览器读取。 */
function buildReplayPage() {
  const unboundMku = mkuResponse.replace(` data-term="${term}"`, '');
  const boundBodyMku = unboundMku.replace('<tbody>', `<tbody data-xnxq01id="${term}">`);
  const boundCellMku = unboundMku.replaceAll('name="kbDataTd">', `name="kbDataTd" data-xnxq01id="${term}">`);
  const conflictingCellMku = mkuResponse.replace('<tbody>', `<tbody data-term="${term}">`)
    .replace('<tr>', `<tr data-term="${term}">`)
    .replace('name="kbDataTd">', `name="kbDataTd" data-term="${term}" data-xnxq01id="${otherTerm}">`);
  const cases = [
    {plan: cugPlan, responses: cugReplies},
    {plan: mkuPlan, responses: mkuReplies},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: boundBodyMku}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: boundCellMku}},
    {plan: cugPlan, responses: {...cugReplies, [cugCourses]: JSON.stringify({kbList: cugResponse.kbList})}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: mkuResponse.replaceAll(term, otherTerm)}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: mkuResponse.replace(' selected', '')}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: unboundMku}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: unboundMku.replace('<tbody>', `<caption>${term}</caption><tbody>`)}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: mkuResponse.replace('<tbody>', `<tbody data-term="${otherTerm}">`)}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: unboundMku.replace('<tr>', `<tr data-term="${term}">`)}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: mkuResponse.replace(`data-term="${term}"`, `data-term="${term}0"`)}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: unboundMku.replace('<td rowspan="2" name="kbDataTd"><ul>',
      '<th rowspan="2" name="kbDataTd"><ul>').replace('</ul></td>', '</ul></th>')}},
    {plan: mkuPlan, responses: mkuReplies, pageOrigin: 'https://bad.example.test'},
    {plan: mkuPlan, responses: mkuReplies, redirect: mkuGet},
    {plan: mkuPlan, responses: mkuReplies, navigation: mkuGet},
    {plan: cugPlan, responses: {...cugReplies, [cugCourses]: 250001}},
    {plan: mkuPlan, responses: {[mkuIndex]: mkuTerms}},
    {plan: mkuPlan, responses: {...mkuReplies, [mkuGet]: conflictingCellMku}},
  ];
  const script = `(${browserReplay})(${JSON.stringify(capture)}, ${JSON.stringify(cases)}, ${JSON.stringify(genericCapture)});`
    .replace(/<\/script/gi, '<\\/script');
  return `<!doctype html><meta charset="UTF-8"><pre id="dawn-replay-result"></pre>${visibilityPage}<script>${script}</script>`;
}

function readReplay(encoded) {
  assert.ok(encoded, 'Chromium 退出前未提交回放结果');
  return JSON.parse(Buffer.from(encoded, 'base64').toString('utf8'));
}

function chromiumExecutable() {
  const explicit = process.env.CHROME_BIN || process.env.DAWN_PILOT_CHROME;
  if (explicit) return explicit;
  const windows = process.platform === 'win32';
  const names = windows ? ['chrome.exe', 'msedge.exe'] : ['google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser'];
  const candidates = (process.env.PATH || '').split(path.delimiter).filter(Boolean)
    .flatMap(dir => names.map(name => path.join(dir, name)));
  if (windows) {
    for (const dir of [process.env.ProgramFiles, process.env['ProgramFiles(x86)'], process.env.LOCALAPPDATA].filter(Boolean)) {
      candidates.push(path.join(dir, 'Google', 'Chrome', 'Application', 'chrome.exe'),
        path.join(dir, 'Microsoft', 'Edge', 'Application', 'msedge.exe'));
    }
  }
  return candidates.find(candidate => {
    try {
      fs.accessSync(candidate, fs.constants.X_OK);
      return fs.statSync(candidate).isFile();
    } catch (_) { return false; }
  });
}

function runChromiumReplay() {
  const chrome = chromiumExecutable();
  assert.ok(chrome, '请为此离线回放指定 CHROME_BIN，或将 Chromium 加入 PATH');
  const scratchRoot = path.resolve(process.env.DAWN_PILOT_SCRATCH || path.join(root, '../../../.codex_tmp/upstream-pilot-replay'));
  fs.mkdirSync(scratchRoot, {recursive: true});
  const scratch = fs.mkdtempSync(path.join(scratchRoot, 'run-'));
  const replay = path.join(scratch, 'offline-replay.html');
  fs.writeFileSync(replay, buildReplayPage());
  const dom = execFileSync(chrome, ['--headless=new', '--disable-gpu', '--no-first-run', '--disable-background-networking',
    '--disable-component-update', '--disable-sync', '--no-default-browser-check', '--disable-extensions', '--disable-dev-shm-usage',
    `--user-data-dir=${path.join(scratch, 'chrome')}`, '--virtual-time-budget=8000', '--dump-dom', pathToFileURL(replay).href],
  {encoding: 'utf8', timeout: 30000, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 4 * 1024 * 1024});
  return readReplay(dom.match(/<pre id="dawn-replay-result">([A-Za-z0-9+/=]+)<\/pre>/)?.[1]);
}

function assertPilotReplay(result) {
  const [cug, mku, mkuBody, mkuCells, ...rejected] = result.pilot;
  assert.equal(cug.result.contentTerm, term, `CUG: ${cug.result.error}, calls=${cug.calls.length}`);
  assert.equal(mku.result.contentTerm, term, `MKU: ${mku.result.error}, calls=${mku.calls.length}`);
  assert.ok(!cug.result.input.includes('ignore') && !mku.result.input.includes('ignore'));
  const cugParsed = parse('cug-01', cug.result.input);
  const mkuParsed = parse('mku-01', mku.result.input);
  assert.equal(mkuBody.result.input, mku.result.input, '数据表的 tbody 绑定也直接覆盖课段');
  assert.equal(mkuCells.result.input, mku.result.input, '各个实际课槽可以单独绑定学期');
  assert.deepEqual(cugParsed.courses.map(course => [course.teacher, course.weeks]), [['甲', [1, 3, 5, 8]], ['乙', [1, 3, 5, 8]]]);
  assert.equal(cugParsed.semesterStartDate, '2026-09-07');
  assert.deepEqual(mkuParsed.courses.map(course => [course.day, course.sections, course.weeks]), [
    [1, [1, 2], [1, 3, 7]], [1, [1, 2], [2, 4, 6, 8]], [2, [3, 4], [2, 5]],
  ]);
  assert.deepEqual(mkuParsed.sectionTimes[1], {startTime: '08:55', endTime: '09:40'});
  assert.equal(mkuParsed.semesterStartDate, '2026-09-07');
  assert.equal(mkuParsed.totalWeeks, undefined);
  assert.deepEqual(rejected.map(attempt => attempt.result?.error ?? null), [
    'semester_unverified', 'semester_mismatch', 'semester_unverified', 'semester_unverified',
    'semester_unverified', 'semester_mismatch', 'semester_unverified', 'semester_unverified', 'unrecognized_page', null,
    'capture_failed', 'entry_mismatch', 'capture_too_large', 'capture_failed', 'semester_mismatch',
  ]);
  assert.deepEqual(rejected[9].calls, []);
  for (const request of cug.calls.concat(mku.calls)) {
    assert.equal(request.mode, 'same-origin');
    assert.equal(request.credentials, 'same-origin');
    assert.equal(request.redirect, 'error');
    assert.equal(request.cache, 'no-store');
  }
  assert.equal(cug.calls[1].body, cugPlan.requests[1].body);
}

function assertGenericReplay(result) {
  const html = result.generic;
  assert.ok(html.includes('colspan="2"') && html.includes('rowspan="2"'));
  assert.ok(!/隐藏整表|祖先透明|祖先裁剪|祖先零盒裁剪|祖先语义隐藏|折叠行|隐藏行|隐藏单元|隐藏教师|同源隐藏框架/.test(html));
  assert.ok(!/透明祖先框架|无布局祖先框架|语义隐藏祖先框架/.test(html));
  const sources = ['common_parser_utils.js', 'catalog_kingosoft_campus.js', 'zhengfang.js'].map(file =>
    fs.readFileSync(path.join(root, 'main/assets/parsers', file), 'utf8'));
  const courses = JSON.parse(vm.runInNewContext(sources.concat('scheduleHtmlParser(html)').join('\n'), {html}, {timeout: 2000}));
  assert.deepEqual(courses.map(course => [course.name, course.day, course.sections]), [
    ['可见首行', 1, [1]], ['可见后续行', 4, [4]], ['可见末行', 5, [5]], ['同源可见框架', 1, [1]], ['显式可见框架', 1, [1]],
  ]);
}

if (require.main === module) {
  let result;
  test.before(() => { result = runChromiumReplay(); });
  test('真实 DOM 合成回放保持学期、冲突、跳周及可核验作息', () => assertPilotReplay(result));
  test('实际通用采集和正方脚本只导入可见课段，包含滚动区后续行和同源框架', () => assertGenericReplay(result));
}

module.exports = {buildReplayPage, readReplay, assertPilotReplay, assertGenericReplay};
