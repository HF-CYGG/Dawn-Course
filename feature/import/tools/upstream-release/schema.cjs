'use strict';

const assert = require('node:assert/strict');

const maxRecipeAgeMs = 7 * 24 * 60 * 60 * 1000;
const stableId = /^[a-z0-9][a-z0-9_-]{0,79}$/;
const controls = /[\u0000-\u001f\u007f-\u009f]/;
const unsafePathEncoding = /%(?:0[0-9a-f]|1[0-9a-f]|25|2e|2f|5c|7f)/i;

/** 与 Android 的严格 UTF-8、对象和深度边界一致，拒绝重复对象键。 */
function readDocument(bytes) {
    const raw = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
    const document = JSON.parse(raw);
    assert(isObject(document), '文档根必须是对象');
    const parents = [];
    for (const token of raw.matchAll(/"(?:[^"\\]|\\[\s\S])*"|[{}\[\]]/g)) {
        const value = token[0];
        if (value === '{' || value === '[') parents.push(value === '{' ? new Set() : null);
        else if (value === '}' || value === ']') parents.pop();
        else if (parents.at(-1) && /^\s*:/.test(raw.slice(token.index + value.length))) {
            const key = JSON.parse(value);
            assert(!parents.at(-1).has(key), '文档包含重复对象键');
            parents.at(-1).add(key);
        }
        assert(parents.length <= 17, '文档嵌套过深');
    }
    assertDepth(document, 0);
    return document;
}

const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const isPositive = value => Number.isSafeInteger(value) && value > 0;

function assertDepth(value, depth) {
    assert(depth <= 16, '文档嵌套过深');
    if (value && typeof value === 'object') {
        for (const child of Object.values(value)) assertDepth(child, depth + 1);
    }
}

function text(value, max, field) {
    assert(typeof value === 'string' && value.length <= max && /\P{Z}/u.test(value) && !controls.test(value), `${field} 无效`);
    return value;
}

function optionalText(row, field, max) {
    return row[field] == null ? null : text(row[field], max, field);
}

function strings(row, field, limit, length) {
    if (!Object.hasOwn(row, field)) return [];
    assert(Array.isArray(row[field]) && row[field].length <= limit, `${field} 无效`);
    return row[field].map(value => text(value, length, field));
}

function id(value, field) {
    assert(typeof value === 'string' && stableId.test(value), `${field} 无效`);
}

function validDate(value) {
    assert(/^\d{4}-\d\d-\d\d$/.test(value) && !Number.isNaN(Date.parse(value)) &&
        new Date(value).toISOString().startsWith(value), '无效的日期');
}

function expiryTime(value) {
    const match = /^(\d{4}-\d\d-\d\d)[Tt](?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?(?:[Zz]|\+00:00)$/.exec(value);
    assert(typeof value === 'string' && match && match[0] === value, 'expiresAt 须为有效 UTC 时间');
    validDate(match[1]);
    const time = Date.parse(value);
    assert(Number.isFinite(time), 'expiresAt 须为有限 UTC 时间');
    return time;
}

/** 默认七天，允许明确指定不超过该窗口的有效截止时间。 */
function releaseExpiry(value, now) {
    if (value === undefined) return new Date(now + maxRecipeAgeMs).toISOString();
    const expiry = expiryTime(value);
    assert(expiry > now && expiry <= now + maxRecipeAgeMs, 'expiresAt 须晚于当前时间且不超过七天');
    return value;
}

function safePath(value) {
    return value.startsWith('/') && !value.includes('//') && !value.includes('\\') && !controls.test(value) &&
        !value.split('/').some(part => part === '.' || part === '..') && !unsafePathEncoding.test(value);
}

/** 用原始路径校验，避免 WHATWG URL 在检查前先归一化路径。 */
function webUrl(value) {
    assert(!controls.test(value) && !/[\p{Z}\\"<>^`{|}]/u.test(value) && !/%(?![0-9a-f]{2})/i.test(value), '网址格式无效');
    const parts = /^(https?):\/\/(\[[0-9a-f:.]+\]|[a-z0-9.-]+)(?::(\d+))?(\/[^?#]*)?(\?[^#]*)?(#.*)?$/i.exec(value);
    assert(parts && parts[0] === value, '网址必须使用 HTTP(S) 主机和精确范围');
    const host = parts[2];
    if (!host.startsWith('[')) {
        const labels = host.replace(/\.$/, '').split('.');
        assert(labels.every(label => /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/i.test(label)), '网址主机无效');
        if (/^[0-9.]+$/.test(host)) {
            assert(labels.length === 4 && labels.every(label => /^\d{1,3}$/.test(label) && Number(label) <= 255), '网址主机无效');
        } else if (labels.length > 1) {
            assert(/^[a-z]/i.test(labels.at(-1)), '网址主机无效');
        }
    }
    const port = parts[3] == null ? null : Number(parts[3]);
    assert(port === null || port >= 1 && port <= 65535, '网址端口无效');
    const scheme = parts[1].toLowerCase();
    const pathname = parts[4] ?? '';
    assert(!/[\[\]]/.test(pathname), '网址路径无效');
    if (host.startsWith('[')) new URL(value);
    return {
        scheme, pathname, query: parts[5], fragment: parts[6],
        origin: `${scheme}://${host.toLowerCase()}${port === null || port === 443 ? '' : `:${port}`}`,
    };
}

function origins(row, field) {
    return strings(row, field, 20, 300).map(value => {
        const url = webUrl(value);
        assert(url.scheme === 'https' && ['', '/'].includes(url.pathname) && !url.query && !url.fragment, `${field} 须为精确 HTTPS 来源`);
        return url.origin;
    });
}

function entry(value, allowHttp = false) {
    const url = webUrl(value);
    assert(!url.fragment && safePath(url.pathname || '/') && (allowHttp || url.scheme === 'https'), '目录入口网址无效');
    return url;
}

function validateAdapter(row, version) {
    for (const field of ['name', 'studentType']) text(row[field], 160, field);
    text(row.provider, 80, 'provider');
    optionalText(row, 'campus', 160);
    optionalText(row, 'parserScope', 512);
    optionalText(row, 'scriptSchoolId', 160);
    optionalText(row, 'supportNote', 512);
    const repository = optionalText(row, 'sourceRepository', 120);
    const sourceRevision = optionalText(row, 'sourceRevision', 40);
    optionalText(row, 'sourceMaintainer', 160);
    const repositories = strings(row, 'sourceRepositories', 2, 120);
    const allowedRepositories = ['ShiGuangSchedule/shiguang_warehouse', 'Mutx163/qingyu_warehouse'];
    assert((repository === null || allowedRepositories.includes(repository)) &&
        (sourceRevision === null || repository !== null && /^[a-f0-9]{40}$/.test(sourceRevision)) &&
        (!repositories.length || repositories.includes(repository) && new Set(repositories).size === repositories.length &&
            repositories.every(value => allowedRepositories.includes(value))), '上游仓库身份无效');
    if (row.issuedSource != null) {
        const issued = row.issuedSource;
        assert(isObject(issued) && Object.keys(issued).length === 3 && allowedRepositories.includes(issued.repository) &&
            /^[a-f0-9]{40}$/.test(text(issued.revision, 40, 'issuedSource.revision')) &&
            /^[A-Za-z0-9_.-]{1,128}$/.test(text(issued.releaseId, 128, 'issuedSource.releaseId')) &&
            issued.releaseId !== '.' && !issued.releaseId.includes('..') &&
            (!row.captureRecipe || issued.releaseId === row.releaseId), '历史签发出处与制品不一致');
    }
    for (const field of ['entryCheckedOn', 'parserCheckedOn']) {
        const date = optionalText(row, field, 10);
        if (date !== null) validDate(date);
    }
    strings(row, 'supports', 24, 120);
    const status = text(row.status, 160, 'status').toLowerCase();
    assert(['pending', 'trial', 'verified', 'unavailable'].includes(status), '入口状态无效');
    assert(['file', 'web'].includes(row.mode), '入口模式无效');
    const login = optionalText(row, 'loginUrl', 2048);
    const capturePaths = strings(row, 'capturePathPrefixes', 32, 512);
    assert(capturePaths.every(value => safePath(value) && !/[?#\p{Z}]/u.test(value)), '采集路径无效');
    const loginOrigins = origins(row, 'loginOrigins');
    const captureOrigins = origins(row, 'captureOrigins');
    const evidence = optionalText(row, 'evidenceUrl', 2048);
    if (evidence !== null) entry(evidence);
    const parsedLogin = login === null ? null : entry(login, row.mode === 'file');
    const pin = ['scriptKey', 'releaseId', 'sha256'].some(field => Object.hasOwn(row, field));
    if (pin) {
        text(row.scriptKey, 512, 'scriptKey');
        text(row.releaseId, 128, 'releaseId');
        assert(/^[0-9a-f]{64}$/.test(text(row.sha256, 64, 'sha256')), '脚本摘要无效');
    }
    if (row.mode === 'file') {
        assert(!pin && !loginOrigins.length && !captureOrigins.length && !capturePaths.length, '文件入口不得授予采集权限');
    } else if (status !== 'unavailable') {
        const displayOnly = version === 3 && status === 'pending' && !login && !loginOrigins.length &&
            !captureOrigins.length && !capturePaths.length && !pin;
        if (!displayOnly) {
            assert(parsedLogin?.scheme === 'https' && loginOrigins.includes(parsedLogin.origin), '网页登录来源无效');
            assert(status === 'pending' && !pin || captureOrigins.length, '可执行网页缺少采集来源');
        }
    }
}

/** 发行全量使用 Android 的领域字段、长度、空值和对象边界。 */
function validateFields(catalog, version) {
    assertDepth(catalog, 0);
    assert(catalog.version === version && isPositive(catalog.revision) && !Object.hasOwn(catalog, 'baseRevision'),
        '发行工具需要有效修订的全量目录');
    const { schools, adapters } = catalog;
    assert(Array.isArray(schools) && schools.length <= 500 && Array.isArray(adapters) && adapters.length <= 2000, '目录列表无效');
    if (Object.hasOwn(catalog, 'expiresAt')) expiryTime(text(catalog.expiresAt, 40, 'expiresAt'));
    const schoolIds = new Set();
    for (const row of schools) {
        assert(isObject(row), '学校须为对象');
        id(row.id, 'school.id');
        assert(!schoolIds.has(row.id), '学校 ID 重复');
        schoolIds.add(row.id);
        text(row.name, 160, 'school.name');
        strings(row, 'aliases', 40, 120);
    }
    const adapterIds = new Set();
    for (const row of adapters) {
        assert(isObject(row), '入口须为对象');
        id(row.id, 'adapter.id');
        id(row.schoolId, 'adapter.schoolId');
        assert(!adapterIds.has(row.id) && schoolIds.has(row.schoolId), '入口 ID 重复或学校无效');
        adapterIds.add(row.id);
        validateAdapter(row, version);
        if (version === 3 && row.captureRecipe != null) {
            assert(isObject(row.captureRecipe) && Object.hasOwn(catalog, 'expiresAt'), '试点目录需要有效期和对象契约');
        }
    }
    return catalog;
}

module.exports = { readDocument, validateFields, releaseExpiry };
