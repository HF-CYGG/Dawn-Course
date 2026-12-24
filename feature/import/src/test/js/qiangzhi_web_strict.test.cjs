// 与手动强智网页相同的共享宿主、内置解析器和局部校验脚本，无设备依赖。
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const src = path.resolve(__dirname, '../../main/assets');
const host = path.resolve(__dirname, '../../../../../app/src/main/assets/runtime/script_host.js');
const sources = [fs.readFileSync(host, 'utf8'), ...[
  'parsers/common_parser_utils.js', 'parsers/catalog_kingosoft_campus.js', 'parsers/qiangzhi.js',
].map(file => fs.readFileSync(path.join(src, file), 'utf8'))];
const guard = fs.readFileSync(path.join(src, 'school-catalog/qiangzhi-web-strict.js'), 'utf8');

const slot = (name, time) => `<div class="timetable_con"><u class="title">${name}</u><span title="节/周">${time}</span></div>`;
const table = content => `<table><tr><td id="1-2">${content}</td></tr></table>`;
const complete = slot('完整课', '(1-2节) 1,3,7周');

function execute(html, strict = true) {
  const setup = strict ? sources.concat(`;(${guard})(53, 64);`) : sources;
  return JSON.parse(vm.runInNewContext(setup.concat(`
    __dawnHost.begin(globalThis, html, {targetType: 'parser'});
    JSON.stringify({result: JSON.parse(__dawnHost.resultJson()), skipped: globalThis.__dc_diag || []});
  `).join('\n'), {html}, {timeout: 2000}));
}

test('完整强智课程按既有解析器进入宿主结果，保留跳周', () => {
  const {result, skipped} = execute(table(complete));
  assert.equal(result.ok, true);
  assert.deepEqual(skipped, []);
  assert.deepEqual(JSON.parse(result.raw).map(course => [course.name, course.weeks, course.sections]), [
    ['完整课', [1, 3, 7], [1, 2]],
  ]);
});

test('列表槽可沿用列表 id 中明确的节次', () => {
  const html = '<table><tr><td id="jc_4-3-4"></td><td><u class="title">列表课</u>1-2周</td></tr></table>';
  const {result, skipped} = execute(html);
  assert.deepEqual(skipped, []);
  assert.deepEqual(JSON.parse(result.raw).map(course => [course.day, course.sections]), [[4, [3, 4]]]);
});

test('明确越界周和节次产生诊断，包括既有提取器会截短的超长数字', () => {
  for (const [time, code] of [
    ['(1-2节) 1-54周', 'no_weeks'], ['(1-2节) 1-214748364701周', 'no_weeks'],
    ['(2-65节) 1-8周', 'no_sections'], ['(1-21474836470节) 1-8周', 'no_sections'],
  ]) {
    const {result, skipped} = execute(table(complete + slot('范围异常课', time)));
    assert.ok(skipped.includes(code), time);
    assert.deepEqual(JSON.parse(result.raw).map(course => course.name), ['完整课']);
  }
});

test('前置或后置单双周的越界或残缺周次字段进入既有拒绝路径', () => {
  for (const time of [
    '节次：1-2节 周次：（单周）1-154', '节次：1-2节 周次：[双]2-154',
    '节次：1-2节 1-154周/双周', '节次：1-2节 周次：（单周）1-',
  ]) {
    const {result, skipped} = execute(table(complete + slot('异常单双周课', time)));
    assert.ok(skipped.includes('no_weeks'), time);
    assert.deepEqual(JSON.parse(result.raw).map(course => course.name), ['完整课']);
  }
});

test('合法的等价前置和后置单双周保留既有周次含义', () => {
  for (const [time, weeks] of [
    ['节次：1-2节 周次：（单周）1-7', [1, 3, 5, 7]],
    ['节次：1-2节 周次：1-7周[单]', [1, 3, 5, 7]],
    ['节次：1-2节 周数：[双]2-8', [2, 4, 6, 8]],
    ['节次：1-2节 （双周）2-8周', [2, 4, 6, 8]],
    ['节次：1-2节 2-8周/双周', [2, 4, 6, 8]],
  ]) {
    const {result, skipped} = execute(table(slot('单双周课', time)));
    assert.deepEqual(skipped, [], time);
    assert.deepEqual(JSON.parse(result.raw).map(course => course.weeks), [weeks], time);
  }
});

test('同一表有完整课与缺节次课时，严格入口产出完整性诊断', () => {
  const html = table(complete + slot('缺节次课', '1-6周'));
  const shared = execute(html, false);
  assert.equal(shared.result.resultCount, 1);
  assert.deepEqual(shared.skipped, []);
  const strict = execute(html);
  assert.equal(strict.result.resultCount, 1);
  assert.ok(strict.skipped.includes('no_sections'));
});
