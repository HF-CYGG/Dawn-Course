'use strict';

// 校验随应用发布的目录；可从只有数字的脱敏排程制作合成正方页面并离线回放。
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { TextDecoder } = require('node:util');

const importRoot = path.resolve(__dirname, '..');
const directory = path.resolve(importRoot, '../../app/src/main/assets/school-directory/directory.json');
const parsers = path.join(importRoot, 'src/main/assets/parsers');

const MAX_DIRECTORY_BYTES = 256 * 1024;
// 构建用 V2 候选仍受有限读大小约束。V2 正式签发和 V3 传输各有自己的上限。
const MAX_CANDIDATE_BYTES = 512 * 1024;
const MAX_HTML_BYTES = 3 * 1024 * 1024;
const PARSER_FILES = new Map([
    ['zhengfang', 'zhengfang.js'], ['qiangzhi', 'qiangzhi.js'], ['kingosoft', 'kingosoft.js'],
]);

function readBounded(file, maxBytes) {
    const fd = fs.openSync(file, 'r');
    try {
        const input = Buffer.alloc(maxBytes + 1);
        let size = 0;
        while (size < input.length) {
            const count = fs.readSync(fd, input, size, input.length - size, null);
            if (count === 0) break;
            size += count;
        }
        assert(size <= maxBytes, '输入超出大小限制');
        return input.subarray(0, size);
    } finally {
        fs.closeSync(fd);
    }
}

function decodeUtf8(bytes) {
    assert(!bytes.subarray(0, 3).equals(Buffer.from([0xef, 0xbb, 0xbf])), '目录和回放输入须为无 BOM 的 UTF-8');
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
}

function readJson(file, maxBytes) {
    return JSON.parse(decodeUtf8(readBounded(file, maxBytes)));
}

function parseCatalogJson(bytes) {
    const raw = decodeUtf8(bytes);
    const parsed = JSON.parse(raw);
    // JSON.parse 已验证语法。遍历结构 token，避免给 Android 会拒绝的重复对象键签名。
    const tokens = /"(?:[^"\\]|\\[\s\S])*"|[{}\[\]:]/g;
    const objects = [];
    for (const token of raw.matchAll(tokens)) {
        const value = token[0];
        if (value === '{') objects.push(new Set());
        else if (value === '[') objects.push(null);
        else if (value === '}' || value === ']') objects.pop();
        else if (value === ':') continue;
        else {
            const keys = objects.at(-1);
            let next = token.index + value.length;
            while (/\s/.test(raw[next] ?? '')) next++;
            if (keys && raw[next] === ':') {
                const key = JSON.parse(value);
                assert(!keys.has(key), '目录包含重复对象键');
                keys.add(key);
                if (parsed?.version === 2 && objects.length === 1 && key === 'baseRevision') {
                    // 保留精确字节签名，客户端按原始整数记法读取基线。
                    assert(/^\s*(?:0|[1-9]\d{0,15})\s*(?=[,}])/.test(raw.slice(next + 1)),
                        '增量基线修订号须为整数，完整目录请省略 baseRevision');
                }
            }
        }
    }
    return parsed;
}

function validDate(value) {
    return typeof value === 'string' && /^\d{4}-\d\d-\d\d$/.test(value) &&
        !Number.isNaN(Date.parse(value)) && new Date(value).toISOString().startsWith(value);
}

/** UTC 时间必须有真实日历日，禁止 Date.parse 将越界日期归一化。 */
function validUtcInstant(value) {
    if (typeof value !== 'string') return false;
    const match = /^(\d{4}-\d{2}-\d{2})T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/.exec(value);
    return match !== null && match[0] === value && validDate(match[1]);
}

function httpsEntry(value) {
    const url = new URL(value);
    assert(url.protocol === 'https:' && !url.search && !url.hash && !url.username && !url.password && !url.port,
        '目录网址必须是无凭据或查询参数的 HTTPS URL');
    return url.hostname;
}

function validateLegacy(schools) {
    assert(Array.isArray(schools) && schools.length > 0 && schools.length <= 500, '学校列表无效');
    const ids = new Set();
    for (const school of schools) {
        assert(/^[a-z0-9-]{1,80}$/.test(school.id) && !ids.has(school.id), '目录 ID 无效或重复');
        ids.add(school.id);
        assert(typeof school.name === 'string' && school.name.trim() && typeof school.system === 'string',
            '需要学校名称与教务系统');
        assert(Array.isArray(school.aliases) && school.aliases.every(alias => typeof alias === 'string' && alias.trim()),
            '学校别名格式无效');
        const loginHost = httpsEntry(school.loginUrl);
        const evidenceHost = httpsEntry(school.evidenceUrl);
        assert(loginHost.split('.').slice(-3).join('.') === evidenceHost.split('.').slice(-3).join('.'),
            '需要同校官方来源');
        assert(validDate(school.entryCheckedOn), '需填写真实的公开入口核对日期');
        assert(['pending', 'replayed'].includes(school.parserStatus), '解析状态无效');
        if (school.parserStatus === 'replayed') {
            assert(validDate(school.parserCheckedOn) && typeof school.parserScope === 'string' && school.parserScope.trim(),
                '回放状态需要日期和明确范围');
        } else {
            assert(school.parserCheckedOn == null && school.parserScope == null, '待验证状态不得附已验证声明');
        }
    }
    return schools;
}

const validId = value => typeof value === 'string' && /^[a-z0-9][a-z0-9_-]{0,79}$/.test(value);
const textField = value => typeof value === 'string' && Boolean(value.trim()) && value.length <= 240;
const validList = (items, check, max) => Array.isArray(items) && items.length <= max &&
    items.every(check) && new Set(items).size === items.length;

function httpsOrigin(value) {
    if (typeof value !== 'string') return false;
    const url = new URL(value);
    return url.protocol === 'https:' && url.origin === value;
}

/** 校验可分发目录。Android 读取仍由应用自己的信任边界裁决。 */
function validateDirectory(bytes, { candidate = false } = {}) {
    const root = parseCatalogJson(bytes);
    if (candidate) assert(root.version === 2 && !Object.hasOwn(root, 'baseRevision'), '候选须为完整 V2 草稿');
    if (root.version === 1) return { ...root, schools: validateLegacy(root.schools) };
    const { version, revision, schools, adapters } = root;
    assert(version === 2 && Number.isSafeInteger(revision) && revision > 0, '目录版本或修订号无效');
    const isDelta = Object.hasOwn(root, 'baseRevision');
    assert(Array.isArray(schools) && (isDelta || schools.length > 0) && schools.length <= 500, '学校列表无效');
    assert(Array.isArray(adapters) && (isDelta || adapters.length > 0) && adapters.length <= 2000, '入口列表无效');
    if (isDelta) {
        assert(Number.isSafeInteger(root.baseRevision) && root.baseRevision >= 0 && root.baseRevision < revision,
            '增量基线修订号无效');
    }
    if (Object.hasOwn(root, 'expiresAt')) {
        assert(validUtcInstant(root.expiresAt), '过期时间须为有效 UTC RFC3339 时间（YYYY-MM-DDTHH:mm:ss[.fraction]Z）');
    }
    const schoolIds = new Set();
    for (const school of schools) {
        assert(validId(school.id) && !schoolIds.has(school.id), '学校 ID 无效或重复');
        assert(textField(school.name) && validList(school.aliases, textField, 40), '学校名称或别名无效');
        schoolIds.add(school.id);
    }
    const adapterIds = new Set();
    for (const item of adapters) {
        assert(validId(item.id) && !adapterIds.has(item.id) && validId(item.schoolId) &&
            (isDelta || schoolIds.has(item.schoolId)), '入口 ID 或关联学校无效');
        adapterIds.add(item.id);
        assert([item.name, item.studentType, item.campus, item.provider].every(textField), '入口名称、身份、校区或系统无效');
        assert(['web', 'file'].includes(item.mode), '入口模式无效');
        assert(['pending', 'trial', 'verified', 'unavailable'].includes(item.status), '入口状态无效');
        // 上游草稿的来源证据在提交锁清单，正式 V2 条目继续要求证据链接和显式列表。
        const compact = candidate && typeof item.sourceRepository === 'string';
        const { supports = compact ? [] : undefined, loginOrigins = compact ? [] : undefined,
            captureOrigins = compact ? [] : undefined } = item;
        if (!compact || Object.hasOwn(item, 'evidenceUrl')) httpsEntry(item.evidenceUrl);
        assert(validDate(item.entryCheckedOn), '需填写公开证据核对日期');
        assert(validList(supports, textField, 24), '支持字段无效');
        assert(validList(loginOrigins, httpsOrigin, 20) && validList(captureOrigins, httpsOrigin, 20),
            '登录或采集源无效');
        if (item.loginUrl != null) {
            httpsEntry(item.loginUrl);
            assert(loginOrigins.includes(new URL(item.loginUrl).origin), '登录 URL 不在登录源内');
        }
        if (item.mode === 'web' && item.status !== 'unavailable') {
            assert(item.loginUrl, '网页入口需要登录地址');
            if (item.status !== 'pending' || item.scriptKey != null) {
                assert(captureOrigins.length, '可解析网页入口需要采集源');
            }
        }
        if (item.mode === 'file') {
            assert(!item.loginUrl && !loginOrigins.length && !captureOrigins.length, '文件入口不能授权采集来源');
        }
        assert(validList(item.capturePathPrefixes ?? [], prefix => typeof prefix === 'string' &&
            /^\/[A-Za-z0-9/_.-]*$/.test(prefix) && !prefix.includes('//') &&
            !prefix.split('/').some(segment => segment === '.' || segment === '..'), 32), '采集路径无效');
        const pinFields = [item.scriptKey, item.releaseId, item.sha256];
        if (pinFields.some(field => field != null)) {
            assert(item.mode === 'web' && textField(item.scriptKey) && textField(item.releaseId) &&
                typeof item.sha256 === 'string' && /^[a-f0-9]{64}$/.test(item.sha256),
                '脚本固定标识必须完整');
        }
        if (item.status === 'verified') {
            assert(validDate(item.parserCheckedOn) && textField(item.parserScope), '实测状态需要核对日期及实测范围');
        }
    }
    if (!isDelta) assert(schools.every(school => adapters.some(item => item.schoolId === school.id)), '学校缺少导入入口');
    return root;
}

function signDirectory(bytes, keyOrLoad) {
    assert(validateDirectory(bytes).version === 2, '签名产物需要 v2 目录');
    const privateKey = typeof keyOrLoad === 'function' ? keyOrLoad() : keyOrLoad;
    assert(privateKey.asymmetricKeyType === 'rsa', '签名密钥须为 RSA');
    const signature = crypto.sign('RSA-SHA256', bytes, privateKey);
    assert(crypto.verify('RSA-SHA256', bytes, crypto.createPublicKey(privateKey), signature), '本机验签失败');
    const envelope = { alg: 'rsa-sha256', payload: bytes.toString('base64'), signature: signature.toString('base64') };
    assert(Buffer.byteLength(JSON.stringify(envelope)) + 1 <= 512 * 1024, '签名信封超过客户端上限');
    return envelope;
}

function executeParser(provider, html) {
    const parserFile = PARSER_FILES.get(provider);
    assert(parserFile, '请选择 zhengfang、qiangzhi 或 kingosoft');
    // 目录兼容脚本沿用历史文件名，三种随包解析器均在通用工具之后加载它。
    const dependencies = ['common_parser_utils.js', 'catalog_kingosoft_campus.js'];
    const code = [...dependencies, parserFile]
        .map(name => fs.readFileSync(path.join(parsers, name), 'utf8')).join('\n');
    // 只执行仓库自带解析器。样本文本始终作为参数传入，不加载外链。
    const raw = vm.runInNewContext(code + '\nJSON.stringify(scheduleHtmlParser(html))', { html }, {
        timeout: 2_000, contextCodeGeneration: { strings: false, wasm: false },
    });
    const decoded = JSON.parse(raw);
    const courses = typeof decoded === 'string' ? JSON.parse(decoded) : decoded;
    assert(Array.isArray(courses) && courses.length <= 2000, '解析器未返回标准课段');
    const bounded = (value, max) => Number.isInteger(value) && value >= 1 && value <= max;
    const slots = (values, max) => Array.isArray(values) && values.length &&
        values.length <= max && values.every(value => bounded(value, max));
    assert(courses.every(course => textField(course.name) && bounded(course.day, 7) &&
        slots(course.weeks, 53) && slots(course.sections, 64)), '课表含缺失或无效周次、节次');
    return courses;
}

const courseColumns = course => [course.name, course.day, course.weeks, course.sections, course.teacher ?? '', course.position ?? ''];
const identity = rows => rows.map(row => JSON.stringify(row)).sort();

function previewDocument(provider, html) {
    const courses = executeParser(provider, html);
    const escape = value => String(value ?? '').replace(/[&<>"']/g, ch => ({
        '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    })[ch]);
    const rows = courses.map(course => '<tr>' + courseColumns(course).map(value =>
        '<td>' + escape(value) + '</td>').join('') + '</tr>').join('\n');
    const status = courses.length ? '请对照合成标注核对课段。' : '未识别课程，请核对教务类型和表格结构。';
    return '<!doctype html><html lang="zh-CN"><meta charset="utf-8">' +
        '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; base-uri \'none\'; form-action \'none\'">' +
        '<title>教务课表解析预览</title><h1>教务课表解析预览</h1><p>' + status + '</p>' +
        '<table border="1"><thead><tr><th>课程</th><th>星期</th><th>周次</th><th>节次</th>' +
        '<th>教师</th><th>地点</th></tr></thead><tbody>' + rows + '</tbody></table></html>\n';
}

function replay(sample, catalog) {
    assert(Object.keys(sample).every(key => ['schoolId', 'slots'].includes(key)), '样本仅允许学校 ID 与数字排程');
    const school = catalog.schools.find(entry => entry.id === sample.schoolId);
    const hasZhengfang = school && (school.system === '正方' ||
        catalog.adapters?.some(item => item.schoolId === school.id && item.provider === 'zhengfang'));
    assert(hasZhengfang, '当前数字回放适用于目录中的正方适配');
    assert(Array.isArray(sample.slots) && sample.slots.length > 0 && sample.slots.length <= 100, '需要 1–100 个课段');
    const rows = new Map();
    const expected = [];
    const range = (start, end) => Array.from({ length: end - start + 1 }, (_, index) => start + index);
    for (const [index, slot] of sample.slots.entries()) {
        assert(Object.keys(slot).length === 6 &&
            ['day', 'start', 'end', 'startWeek', 'endWeek', 'weekType'].every(key => Number.isInteger(slot[key])),
        '课段只允许星期、节次、周次与单双周数字');
        const { day, start, end, startWeek, endWeek, weekType } = slot;
        assert(day >= 1 && day <= 7 && start >= 1 && end >= start && end <= 30 &&
            startWeek >= 1 && endWeek >= startWeek && endWeek <= 30 && [0, 1, 2].includes(weekType), '课段超出回放范围');
        const name = `合成课程${index + 1}`;
        const parity = ['', '(单周)', '(双周)'][weekType];
        const id = `${day}-${start}`;
        const block = `<div class="timetable_con"><div class="title">${name}</div><span title="节/周">(${start}-${end}节) ${startWeek}-${endWeek}周${parity}</span></div>`;
        rows.set(id, (rows.get(id) || '') + block);
        const weeks = range(startWeek, endWeek).filter(week => weekType === 0 || week % 2 === weekType % 2);
        assert(weeks.length > 0, '课段没有实际教学周');
        expected.push([name, day, weeks, range(start, end)]);
    }
    const html = '<table>' + [...rows].map(([id, contents]) => `<tr><td id="${id}">${contents}</td></tr>`).join('') + '</table>';
    const courses = executeParser('zhengfang', html);
    assert.deepEqual(identity(courses.map(course => courseColumns(course).slice(0, 4))),
        identity(expected), '解析结果与脱敏排程标注不一致');
    console.log(`合成回放通过，共 ${expected.length} 个课段`);
}

function main([command, a, b, c, extra]) {
    if (command === 'sync') {
        const { spawnSync } = require('node:child_process');
        const script = path.join(__dirname, 'upstream-sync', 'sync.py');
        const result = spawnSync(process.env.DAWN_UPSTREAM_PYTHON || 'python',
            ['-B', '-X', 'utf8', script, ...process.argv.slice(3)], {
                stdio: 'inherit',
                env: { ...process.env, DAWN_UPSTREAM_NODE: process.execPath },
            });
        assert(!result.error, '无法启动 Python，请核对 Python 和 DAWN_UPSTREAM_PYTHON');
        process.exitCode = result.status ?? 1;
        return;
    }
    if (command === 'sign') {
        assert(a && b && c && !extra, '用法：sign <目录 JSON> <维护者 RSA PEM 路径> <输出信封 JSON>');
        const bytes = readBounded(a, MAX_DIRECTORY_BYTES);
        // 输入通过校验后再读取维护者提供的密钥。
        const envelope = signDirectory(bytes, () => crypto.createPrivateKey(readBounded(b, 64 * 1024)));
        fs.writeFileSync(c, JSON.stringify(envelope) + '\n', { flag: 'wx' });
        return;
    }
    if (command === 'preview') {
        assert(a && b && c && !extra, '用法：preview <教务类型> <UTF-8 HTML> <输出 HTML>');
        const sample = decodeUtf8(readBounded(b, MAX_HTML_BYTES));
        fs.writeFileSync(c, previewDocument(a, sample), { flag: 'wx' });
        return;
    }
    if (command === 'validate' || command === 'validate-candidate') {
        assert(a && !b, `用法：${command} <目录 JSON>`);
        const candidate = command === 'validate-candidate';
        const catalog = validateDirectory(readBounded(a, candidate ? MAX_CANDIDATE_BYTES : MAX_DIRECTORY_BYTES), { candidate });
        console.log('学校目录通过，共 %d 所学校', catalog.schools.length);
        return;
    }
    assert(!a, '用法：node school-directory.cjs [合成排程.json] | sync --output <新候选目录> [--help]');
    const catalog = validateDirectory(readBounded(directory, MAX_DIRECTORY_BYTES));
    console.log('学校目录通过，共 %d 所学校', catalog.schools.length);
    if (command) replay(readJson(command, 64 * 1024), catalog);
}

module.exports = { validateDirectory, signDirectory, executeParser, previewDocument, courseColumns, identity };

if (require.main === module) {
    try {
        main(process.argv.slice(2));
    } catch (error) {
        console.error(error.code === 'ERR_ASSERTION' ? error.message : '无法读取输入或写入输出文件');
        process.exitCode = 1;
    }
}
