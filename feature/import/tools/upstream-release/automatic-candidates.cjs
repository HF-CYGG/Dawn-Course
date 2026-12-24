'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { readDocument, validateFields } = require('./schema.cjs');

const sourceRepositories = Object.freeze({
    shiguang: 'ShiGuangSchedule/shiguang_warehouse',
    qingyu: 'Mutx163/qingyu_warehouse',
});
const fixedOrigin = 'https://yyh163.xyz:10000';
const mkuAsset = 'resources/MKU/mku.js';
// 两份结构锁的唯一区别是轻屿兼容前缀。只提取十进制分钟，不保留任一浏览器包装层。
const mkuFingerprints = Object.freeze({
    shiguang: 'e4532974d2ca71dea81983f63414dd6b0fe7b1adcb4a89c7130eb094de01fc73',
    qingyu: '6a79c5932dea013e49910ed6505129c59231bc8e970aa4b47cb3ac405cf7f044',
});
const scriptLimit = 512 * 1024;
const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const isCommit = value => typeof value === 'string' && /^[a-f0-9]{40}$/.test(value);
const isDigest = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
const isId = value => typeof value === 'string' && /^[a-z0-9][a-z0-9_-]{0,79}$/.test(value);
const recordPattern = /^(?:shiguang|qingyu)\/(?:resources|qingyu_only)\/[A-Za-z0-9_-]{1,80}\/[A-Za-z0-9_-]{1,80}$/;

function readLocal(root, segments, limit) {
    assert(segments.length > 0, '候选文件路径无效');
    let current = root;
    for (const segment of segments.slice(0, -1)) {
        current = path.join(current, segment);
        assert(!fs.lstatSync(current).isSymbolicLink(), '候选文件不能使用链接');
    }
    const filename = path.join(current, segments[segments.length - 1]);
    // 单一文件描述符原子打开并基于 fd 核验类型与上限，消除先查后读的文件系统竞态。
    const openFlags = fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0);
    const fd = fs.openSync(filename, openFlags);
    try {
        const stat = fs.fstatSync(fd);
        assert(stat.isFile() && stat.size <= limit, '候选文件大小或类型不符');
        const buffer = Buffer.alloc(limit + 1);
        let count = 0;
        while (count <= limit) {
            const read = fs.readSync(fd, buffer, count, buffer.length - count, null);
            if (!read) break;
            count += read;
        }
        assert(count <= limit, '候选文件大小不符');
        return buffer.subarray(0, count);
    } finally {
        fs.closeSync(fd);
    }
}

/** 只读取编译期允许的数字。即使输入内容存在浏览器调用，原始脚本也从不执行。 */
function mkuMinutes(sourceBytes, fingerprint) {
    const text = new TextDecoder('utf-8', { fatal: true }).decode(sourceBytes).replaceAll('\r\n', '\n');
    const matches = [...text.matchAll(/^const MKU_(SECTION|BREAK)_MINUTES = ([0-9]{1,2});$/gm)];
    if (matches.length !== 2 || sha(text.replace(/^const MKU_(SECTION|BREAK)_MINUTES = [0-9]{1,2};$/gm,
        'const MKU_$1_MINUTES = <number>;')) !== fingerprint) return null;
    const section = Number(matches.find(match => match[1] === 'SECTION')?.[2]);
    const gap = Number(matches.find(match => match[1] === 'BREAK')?.[2]);
    return section >= 20 && section <= 90 && gap >= 0 && gap <= 30 ? { section, gap } : null;
}

const clock = minutes => `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;

/** 对生成的纯解析器回放真实的投影字段。匹配与不匹配的连堂时长均须成立。 */
function replayMku(parser, { section, gap }) {
    const rows = [
        { name: '数据结构', teacher: '甲', position: '一教', time: '1,3,7周[1-2节]', day: 1, from: 1, to: 2 },
        { name: '数据结构', teacher: '乙', position: '二教', time: '1-8双周[1-2节]', day: 1, from: 1, to: 2 },
    ];
    function parse(end) {
        const input = JSON.stringify({ rows, sectionTimes: [{ from: 1, to: 2, start: '08:00', end }] });
        return JSON.parse(vm.runInNewContext(`${parser}\nJSON.stringify(scheduleHtmlParser(input))`, { input }, {
            timeout: 1000, contextCodeGeneration: { strings: false, wasm: false },
        }));
    }
    const end = 480 + section * 2 + gap;
    const result = parse(clock(end));
    assert.deepEqual(result.courses, [
        { name: '数据结构', teacher: '甲', position: '一教', day: 1, weeks: [1, 3, 7], sections: [1, 2] },
        { name: '数据结构', teacher: '乙', position: '二教', day: 1, weeks: [2, 4, 6, 8], sections: [1, 2] },
    ]);
    assert.deepEqual(result.sectionTimes, [
        { startTime: '08:00', endTime: clock(480 + section) },
        { startTime: clock(480 + section + gap), endTime: clock(end) },
    ]);
    assert(!Object.hasOwn(parse(clock(end + 1)), 'sectionTimes'));
}

function compileMku(source, fingerprint, readParser) {
    const minutes = mkuMinutes(source, fingerprint);
    if (!minutes) return { reason: 'UPSTREAM_SHAPE_UNSUPPORTED' };
    let body = new TextDecoder('utf-8', { fatal: true }).decode(readParser('mku-01.js')).replaceAll('\r\n', '\n');
    const declarations = [['sectionMinutes', minutes.section], ['breakMinutes', minutes.gap]];
    for (const [name, value] of declarations) {
        const declaration = new RegExp(`^  const ${name} = [0-9]{1,2};$`, 'gm');
        assert([...body.matchAll(declaration)].length === 1, '可信适配模板缺少分钟声明');
        body = body.replace(declaration, `  const ${name} = ${value};`);
    }
    try {
        replayMku(body, minutes);
        const bytes = Buffer.from(body);
        return { bytes, digest: sha(bytes) };
    } catch {
        return { reason: 'PARSER_REPLAY_FAILED' };
    }
}

/** 评估只使用双源同步的公开身份、固定轨道和摘要，不读取仓库声明中的任意 URL。 */
function assessCandidates(candidateRoot, readParser) {
    const root = fs.realpathSync(candidateRoot);
    const inventory = readDocument(readLocal(root, ['inventory.json'], 32 * 1024 * 1024));
    const draft = validateFields(readDocument(readLocal(root, ['catalog-draft.json'], scriptLimit)), 2);
    assert(inventory.version === 1 && inventory.sources && inventory.adapters && inventory.assets, '双源候选清单无效');
    const sources = Object.entries(sourceRepositories).map(([source, repository]) => {
        const info = inventory.sources[source];
        assert(info?.source === source && info.repository === repository && isCommit(info.commit), '候选仓库身份不一致');
        return { source, repository, revision: info.commit };
    });
    const sourceByName = new Map(sources.map(row => [row.source, row]));
    const adapters = new Map(draft.adapters.map(row => [row.id, row]));
    const rows = [];
    const mkuCandidates = [];
    for (const [recordId, row] of Object.entries(inventory.adapters)) {
        const source = sourceByName.get(row.source);
        assert(source && recordPattern.test(recordId) && recordId.startsWith(`${row.source}/`) && isDigest(row.scriptSha256),
            '候选适配记录身份无效');
        const adapterIds = row.catalogAdapterIds ?? [];
        assert(Array.isArray(adapterIds) && adapterIds.every(id => isId(id) && adapters.has(id)), '候选映射无效');
        const assessment = {
            recordId, source: source.source, repository: source.repository, observedRevision: source.revision,
            observedDigest: row.scriptSha256, adapterIds, ...(isId(row.schoolId) ? { schoolId: row.schoolId } : {}),
            verification: 'PENDING', reason: 'CAPTURE_CONTRACT_UNAVAILABLE',
        };
        if (row.entryDisposition === 'identity-conflict') assessment.reason = 'SCHOOL_IDENTITY_CONFLICT';
        if (row.entryDisposition === 'entry-url-review') assessment.reason = 'ENTRY_ORIGIN_UNVERIFIED';
        if (row.upstreamSchoolId === 'CUG' && row.upstreamAdapterId === 'CUG_01') assessment.reason = 'LOOPBACK_ONLY';
        if (recordId === `${row.source}/resources/MKU/MKU_01`) {
            const mkuOrigin = 'https://jwgl.mku.edu.cn';
            const target = adapterIds.map(id => adapters.get(id)).find(adapter =>
                adapter.schoolId === 'minnan-university-of-science-and-technology' && adapter.mode === 'web' &&
                adapter.loginUrl === `${mkuOrigin}/` && Array.isArray(adapter.loginOrigins) &&
                adapter.loginOrigins.some(origin => {
                    if (typeof origin !== 'string') return false;
                    try {
                        return new URL(origin).origin === mkuOrigin && origin === mkuOrigin;
                    } catch {
                        return false;
                    }
                }));
            const asset = inventory.assets[`${row.source}/${mkuAsset}`];
            if (!target || row.schoolId !== target.schoolId || row.scriptPath !== mkuAsset || row.timeSchemesPath != null) {
                assessment.reason = 'CAPTURE_IDENTITY_CHANGED';
            } else if (asset?.source !== row.source || asset.repository !== source.repository || asset.commit !== source.revision ||
                asset.sha256 !== assessment.observedDigest || asset.kind !== 'browser-script-source' || asset.relativePath !== mkuAsset) {
                assessment.reason = 'ASSET_LOCK_MISMATCH';
            } else {
                try {
                    const bytes = readLocal(root, ['assets', row.source, ...mkuAsset.split('/')], scriptLimit);
                    const result = bytes.length === asset.bytes && sha(bytes) === asset.sha256
                        ? compileMku(bytes, mkuFingerprints[row.source], readParser) : { reason: 'ASSET_LOCK_MISMATCH' };
                    assessment.reason = result.reason ?? null;
                    if (result.bytes) {
                        assessment.verification = 'PASSED';
                        assessment.verifiedDigest = result.digest;
                        const maintainer = /^[\p{L}\p{N}_. -]{1,80}$/u.test(row.maintainer ?? '') ? row.maintainer : null;
                        mkuCandidates.push({ ...result, assessment, target, provenance: {
                            sourceRepository: source.repository, sourceRevision: source.revision,
                            ...(maintainer ? { sourceMaintainer: maintainer } : {}),
                        } });
                    }
                } catch {
                    assessment.reason = 'CANDIDATE_READ_OR_REPLAY_FAILED';
                }
            }
        }
        rows.push(assessment);
    }
    return { draft, sources, rows, mkuCandidates };
}

module.exports = { assessCandidates, fixedOrigin };
