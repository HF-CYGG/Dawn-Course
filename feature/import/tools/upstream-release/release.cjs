'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { pilots, scriptKey } = require('./contracts.cjs');
const { readDocument, validateFields, releaseExpiry } = require('./schema.cjs');
const { withStageLock } = require('./stage-lock.cjs');
const { assessCandidates, fixedOrigin } = require('./automatic-candidates.cjs');

const maxFeedBytes = 512 * 1024;
const maxBundleBytes = 4 * maxFeedBytes;
const defaultCatalog = path.resolve(__dirname, '../../../../app/src/main/assets/school-directory/directory.json');
const pilotScripts = path.resolve(__dirname, '../upstream-pilots');
const feedPath = 'scripts/school-directory/upstream-v1.json';
const noticePath = 'scripts/school-directory/upstream-MIT.txt';
const manifestPath = 'scripts/school-directory/manifest.json';
const algorithm = 'rsa-sha256';

/** 使用与 registry 相同的紧凑递归键排序签名。 */
function stableJson(value) {
    if (Array.isArray(value)) return `[${value.map(stableJson).join(',')}]`;
    if (value && typeof value === 'object') {
        return `{${Object.keys(value).sort().map(key => `${JSON.stringify(key)}:${stableJson(value[key])}`).join(',')}}`;
    }
    return JSON.stringify(value);
}

const jsonBytes = value => Buffer.from(JSON.stringify(value));
const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const bundlePath = releaseId => `scripts/school-directory/releases/${releaseId}/bundle.json`;
const positive = value => Number.isSafeInteger(value) && value > 0;
const segment = value => typeof value === 'string' && /^[A-Za-z0-9_.-]{1,128}$/.test(value) &&
    value !== '.' && !value.includes('..');
const provenanceFields = ['sourceRepository', 'sourceRevision', 'sourceMaintainer', 'sourceRepositories', 'issuedSource'];

function readBytes(filename, limit = maxFeedBytes) {
    const input = fs.openSync(filename, 'r');
    try {
        const buffer = Buffer.alloc(limit + 1);
        let count = 0;
        while (count <= limit) {
            const read = fs.readSync(input, buffer, count, buffer.length - count, null);
            if (!read) break;
            count += read;
        }
        assert(count <= limit, '输入超出大小限制');
        return buffer.subarray(0, count);
    } finally {
        fs.closeSync(input);
    }
}

function optionalBytes(filename, limit) {
    try {
        return readBytes(filename, limit);
    } catch (error) {
        if (error.code !== 'ENOENT') throw error;
        return null;
    }
}

function decode(bytes) {
    return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
}

function strictBase64(encoded) {
    assert(typeof encoded === 'string', '验签编码无效');
    const bytes = Buffer.from(encoded, 'base64');
    assert(bytes.length && bytes.toString('base64') === encoded, '验签编码无效');
    return bytes;
}

function signer(key) {
    assert(key.asymmetricKeyType === 'rsa' && key.asymmetricKeyDetails.modulusLength >= 2048, '需要至少 2048 位 RSA 密钥');
    const pub = crypto.createPublicKey(key);
    function verify(bytes, signature) {
        assert(crypto.verify('RSA-SHA256', bytes, pub, strictBase64(signature)), 'RSA 签名无效');
    }
    function sign(bytes) {
        const signature = crypto.sign('RSA-SHA256', bytes, key).toString('base64');
        verify(bytes, signature);
        return signature;
    }
    return { verify, sign };
}

function decodeDocument(bytes, seal, kind = 'manifest') {
    const payload = readDocument(bytes);
    const { alg, signature, bundleAlg, bundleSignature } = payload;
    const document = kind === 'bundle' ? { alg: bundleAlg, signature: bundleSignature } : { alg, signature };
    assert(document.alg === algorithm, 'registry 算法无效');
    delete payload[kind === 'bundle' ? 'bundleAlg' : 'alg'];
    delete payload[kind === 'bundle' ? 'bundleSignature' : 'signature'];
    seal.verify(Buffer.from(stableJson(payload)), document.signature);
    return payload;
}

function readFeed(bytes, seal) {
    const envelope = readDocument(bytes);
    assert(envelope.alg === algorithm && Object.keys(envelope).length === 3, '目录信封无效');
    const payload = strictBase64(envelope.payload);
    seal.verify(payload, envelope.signature);
    return validateFields(readDocument(payload), 3);
}

function pinFor(bundle) {
    return { scriptKey: bundle.scriptKey, releaseId: bundle.releaseId, sha256: bundle.script.sha256 };
}

function assertPin(adapter, bundle) {
    const pin = pinFor(bundle);
    for (const key of Object.keys(pin)) assert(adapter[key] === pin[key], '目录 pin 和 bundle 不匹配');
}

function verifyBundle(bytes, seal, pilot, releaseId) {
    const bundle = decodeDocument(bytes, seal, 'bundle');
    assert(segment(releaseId) && bundle.releaseId === releaseId && bundle.scriptKey === scriptKey(pilot) &&
        bundle.targetType === 'parser' && bundle.category === 'parsers' && bundle.name === pilot.filename &&
        bundle.scopeKind === 'school' && bundle.scopeId === pilot.schoolId && bundle.schoolSystemType === pilot.system &&
        positive(bundle.version) && bundle.version <= 2147483647 && bundle.parserApiVersion === 1 &&
        bundle.runnerContractVersion === 1, '不可变 bundle 的学校作用域或协议无效');
    assert(Array.isArray(bundle.dependencies) && bundle.dependencies.length === 0, '纯解析试点不能声明外部依赖');
    assert(typeof bundle.script?.content === 'string' && bundle.script.content.trim().length &&
        bundle.script.alg === algorithm, '不可变正文无效');
    const bytesInScript = Buffer.from(bundle.script.content);
    assert(bytesInScript.length <= maxFeedBytes && sha(bytesInScript) === bundle.script.sha256, '正文摘要无效');
    seal.verify(bytesInScript, bundle.script.signature);
    return bundle;
}

function generateBundle(pilot, spec, sourceBytes, seal) {
    assert(segment(spec.releaseId) && positive(spec.version) && spec.version <= 2147483647, '脚本版本或 ID 无效');
    const content = decode(sourceBytes);
    // 只读取构建输入中的纯解析器，语法校验不会执行脚本。
    new vm.Script(content, { filename: pilot.filename });
    assert(sourceBytes.equals(Buffer.from(content)), '解析器正文 UTF-8 无效');
    const payload = {
        releaseId: spec.releaseId, scriptKey: scriptKey(pilot), targetType: 'parser', category: 'parsers',
        name: pilot.filename, version: spec.version, scopeKind: 'school', scopeId: pilot.schoolId,
        schoolSystemType: pilot.system, parserApiVersion: 1, runnerContractVersion: 1,
        script: { content, sha256: sha(sourceBytes), signature: seal.sign(sourceBytes), alg: algorithm }, dependencies: [],
    };
    const bytes = jsonBytes({ ...payload, bundleAlg: algorithm, bundleSignature: seal.sign(Buffer.from(stableJson(payload))) });
    assert(bytes.length <= maxBundleBytes, 'bundle 超过客户端大小限制');
    return { bundle: verifyBundle(bytes, seal, pilot, spec.releaseId), bytes };
}

function descriptor(bundle, origin) {
    const { script, dependencies, ...scope } = bundle;
    const bundleUrl = `${origin}/${bundlePath(bundle.releaseId)}`;
    const route = bundleUrl.slice(0, bundleUrl.lastIndexOf('/'));
    return {
        ...scope, scriptId: bundle.scriptKey, bundleUrl, url: `${route}/content.js`, metaUrl: `${route}/meta.json`,
        sha256: script.sha256, signature: script.signature, alg: script.alg,
        releaseStage: 'active', channel: 'stable', priority: 100, selectionPolicy: 'auto', schoolBindingId: null,
        schoolIds: [bundle.scopeId], schoolSystemTypes: [bundle.schoolSystemType], dependencies,
        rolloutPercent: 100, killSwitch: false, minAppVersionCode: 0, maxAppVersionCode: null, changelog: '',
    };
}

/** 源目录相同 ID 的入口由现有列表决定，附加候选只增加资料。 */
function mergeRows(...groups) {
    const result = new Map();
    for (const group of groups) {
        for (const row of group ?? []) {
            if (!result.has(row.id)) result.set(row.id, row);
        }
    }
    return [...result.values()];
}

function activate(adapter, pilot, bundle, baseline) {
    const login = adapter.loginUrl == null ? baseline : adapter;
    assert(login?.loginUrl, '批准试点缺少已知登录入口');
    const activated = {
        ...adapter, status: 'trial', captureOrigins: [pilot.origin], capturePathPrefixes: [pilot.prefix],
        loginUrl: login.loginUrl, loginOrigins: (login.loginOrigins ?? []).filter(origin => pilot.loginOrigins.includes(origin)),
        ...pinFor(bundle), captureRecipe: { kind: pilot.kind, origin: pilot.origin, termEvidence: pilot.termEvidence, requests: pilot.requests },
    };
    // 手动选择另一不可变包时，不能沿用原包的出处。
    if (adapter.releaseId && adapter.releaseId !== bundle.releaseId) {
        for (const field of provenanceFields) delete activated[field];
    }
    return activated;
}

/** 外部草稿只提供展示资料，撤回也通过清除同一组授权字段生效。 */
function displayOnly(adapter, status = adapter.status.toLowerCase() === 'unavailable' ? 'unavailable' : 'pending', compact = false) {
    const row = { ...adapter, status };
    for (const key of ['loginOrigins', 'captureOrigins', 'capturePathPrefixes', 'supports']) {
        if (compact) delete row[key];
        else row[key] = [];
    }
    for (const key of ['loginUrl', 'scriptKey', 'releaseId', 'sha256', 'scriptSchoolId', 'captureRecipe', 'parserScope', 'parserCheckedOn']) {
        delete row[key];
    }
    return row;
}

/** CLI 的每个实际写入路径都留在独立暂存树内，已有目录联接和符号链接视为无效输入。 */
function stagePath(out, relative) {
    let current = out;
    for (const segment of relative.split('/')) {
        assert(segment && segment !== '.' && segment !== '..' && !segment.includes('\\'), '暂存路径无效');
        current = path.join(current, segment);
        const stat = fs.lstatSync(current, { throwIfNoEntry: false });
        assert(!stat?.isSymbolicLink(), '暂存路径包含目录联接或符号链接');
    }
    return current;
}

function atomicWrite(target, bytes) {
    fs.mkdirSync(path.dirname(target), { recursive: true });
    const pending = `${target}.${crypto.randomUUID()}.tmp`;
    const output = fs.openSync(pending, 'wx');
    try {
        try {
            fs.writeFileSync(output, bytes);
            fs.fsyncSync(output);
        } finally {
            fs.closeSync(output);
        }
        fs.renameSync(pending, target);
    } finally {
        if (fs.existsSync(pending)) fs.unlinkSync(pending);
    }
}

/** 同一发行目录的 bundle、正文及元数据一起可见，已存在的 release ID 保持不可变。 */
function installBundle(out, entry) {
    const target = path.dirname(stagePath(out, bundlePath(entry.bundle.releaseId)));
    assert(!fs.existsSync(target), '不可变 release ID 已被占用');
    const parent = path.dirname(target);
    fs.mkdirSync(parent, { recursive: true });
    const pending = fs.mkdtempSync(path.join(parent, '.release-'));
    const { content, ...proof } = entry.bundle.script;
    const meta = { ...proof, releaseId: entry.bundle.releaseId, scriptKey: entry.bundle.scriptKey, version: entry.bundle.version };
    const documents = { 'bundle.json': entry.bytes, 'content.js': Buffer.from(content), 'meta.json': jsonBytes(meta) };
    try {
        for (const [name, bytes] of Object.entries(documents)) atomicWrite(path.join(pending, name), bytes);
        fs.renameSync(pending, target);
    } finally {
        if (fs.existsSync(pending)) {
            for (const name of Object.keys(documents)) {
                const file = path.join(pending, name);
                if (fs.existsSync(file)) fs.unlinkSync(file);
            }
            fs.rmdirSync(pending);
        }
    }
}

function requirePilotAdapter(row, pilot) {
    assert(row.schoolId === pilot.schoolId && row.provider === pilot.provider && row.mode === 'web' &&
        row.studentType === 'undergraduate' && (row.scriptSchoolId ?? pilot.schoolId) === pilot.schoolId,
    '试点目录身份错误');
    const recipe = row.captureRecipe;
    assert(['trial', 'verified'].includes(row.status) && row.scriptKey === scriptKey(pilot) && segment(row.releaseId) &&
        recipe && Object.keys(recipe).length === 4 && recipe.kind === pilot.kind && recipe.origin === pilot.origin &&
        recipe.termEvidence === pilot.termEvidence, '试点配置或脚本 pin 无效');
    assert(stableJson(row.captureOrigins) === stableJson([pilot.origin]) &&
        (row.loginOrigins ?? []).every(origin => pilot.loginOrigins.includes(origin)), '试点来源超出批准范围');
    const requests = recipe.requests;
    const allowed = pilot.requests.map(stableJson);
    assert(Array.isArray(requests) && requests.every(request => allowed.includes(stableJson(request))) &&
        new Set(requests.map(request => request.id)).size === requests.length &&
        allowed.slice(0, 2).every(request => requests.some(candidate => stableJson(candidate) === request)), '试点请求超出批准范围');
    const prefixes = row.capturePathPrefixes ?? [];
    assert(prefixes.length > 0 && prefixes.every(prefix => prefix === pilot.prefix || prefix === `${pilot.prefix}/` ||
        pilot.requests.some(request => request.path === prefix)) && requests.every(request => prefixes.some(prefix =>
        request.path === prefix || request.path.startsWith(prefix.endsWith('/') ? prefix : `${prefix}/`))), '试点采集路径超出批准范围');
}

function readV2(filename) {
    return validateFields(readDocument(readBytes(filename)), 2);
}

/** 只在本地暂存树运作。先落盘不可变包和审计清单，再原子切换签名目录。 */
function prepareRelease({ out, origin, revision, approvals = [], withdrawals = [], expiresAt, catalogPath, draftPath, key,
    fixtureOnly = false, candidateRoot, readParser = filename => readBytes(path.join(pilotScripts, filename)) }) {
    const registry = new URL(origin);
    assert(registry.origin === origin && registry.protocol === 'https:', 'registry 须指定精确 HTTPS origin');
    const cugFixture = fixtureOnly === true && ['localhost', '127.0.0.1', '[::1]'].includes(registry.hostname);
    const automatic = candidateRoot ? assessCandidates(candidateRoot, readParser) : null;
    assert(!automatic || (!catalogPath && !draftPath && origin === fixedOrigin && !fixtureOnly && revision === undefined &&
        approvals.length === 0 && withdrawals.length === 0 && expiresAt === undefined), '自动签发只允许固定目录及已校验候选');
    assert(Array.isArray(approvals) && Array.isArray(withdrawals) &&
        (automatic || positive(revision) && approvals.length + withdrawals.length > 0),
        '需要更高修订及明确的试点批准或撤回');
    const withdrawn = new Set(withdrawals);
    assert(withdrawn.size === withdrawals.length && withdrawals.every(id => typeof id === 'string' && Object.hasOwn(pilots, id)),
        '撤回试点未知或重复');
    const baseline = readV2(defaultCatalog);
    const additions = automatic ? [automatic.draft] : [catalogPath, draftPath].filter(Boolean).map(readV2);
    const seal = signer(key);
    return withStageLock(out, () => {
        const targetFeed = stagePath(out, feedPath);
        const targetManifest = stagePath(out, manifestPath);
        const previousBytes = optionalBytes(targetFeed);
        const previous = previousBytes ? readFeed(previousBytes, seal) : null;
        if (automatic) selectAutomaticMku(automatic, previous?.adapters.find(row => row.id === 'mku-web'));
        if (automatic) revision = (previous?.revision ?? 0) + 1;
        assert(revision > (previous?.revision ?? 0), 'V3 目录修订必须递增');
        const manifestBytes = approvals.length || automatic ? optionalBytes(targetManifest, maxBundleBytes) : null;
        const prior = manifestBytes ? decodeDocument(manifestBytes, seal) : { scripts: [] };
        assert(Array.isArray(prior.scripts), '旧 manifest 无效');

        const currentPins = new Map();
        for (const adapter of previous?.adapters ?? []) {
            if (!adapter.captureRecipe) continue;
            const entry = Object.entries(pilots).find(([, pilot]) => pilot.ids.includes(adapter.id));
            assert(entry, '旧试点作用域无效');
            const [id, pilot] = entry;
            assert(id !== 'CUG_01' || cugFixture, '已有 CUG 夹具发布，须继续使用回环 HTTPS 夹具配置');
            requirePilotAdapter(adapter, pilot);
            const knownPin = currentPins.get(id);
            assert(!knownPin || (knownPin.releaseId === adapter.releaseId && knownPin.sha256 === adapter.sha256),
                '旧目录同轨道 pin 不一致');
            currentPins.set(id, adapter);
        }
        for (const id of withdrawn) assert(currentPins.has(id), '只能撤回当前已批准的试点');

        const readBundle = (pilot, id) => verifyBundle(readBytes(stagePath(out, bundlePath(id)), maxBundleBytes), seal, pilot, id);
        const current = new Map();
        for (const [id, adapter] of currentPins) {
            // 即使旧包丢失或损坏，也能移除这份已签目录中的授权。
            if (withdrawn.has(id)) continue;
            const bundle = readBundle(pilots[id], adapter.releaseId);
            assertPin(adapter, bundle);
            current.set(id, bundle);
        }

        const planned = new Map();
        const newArtifacts = new Map();
        if (automatic?.mku && current.get('MKU_01')?.script.sha256 !== automatic.mku.digest) {
            const pilot = pilots.MKU_01;
            const maxVersion = Math.max(current.get('MKU_01')?.version ?? 0, ...prior.scripts.filter(row =>
                row.scriptKey === scriptKey(pilot)).map(row => row.version));
            const version = maxVersion + 1;
            approvals = [{ pilot: 'MKU_01', version, releaseId: `upstream-mku-${version}-${automatic.mku.digest.slice(0, 24)}` }];
        }
        for (const spec of approvals) {
            assert(spec && Object.hasOwn(pilots, spec.pilot) && !planned.has(spec.pilot) && !withdrawn.has(spec.pilot),
                '试点未知、重复或同时撤回');
            if (spec.pilot === 'CUG_01') {
                assert(cugFixture, 'CUG 真实采集 origin 待证实，只能生成回环 HTTPS 夹具');
            }
            const pilot = pilots[spec.pilot];
            const priorBundle = current.get(spec.pilot);
            if (spec.reuseReleaseId != null) {
                assert(Object.keys(spec).length === 2 && segment(spec.reuseReleaseId) && priorBundle, '回滚需现行 pin 和旧 release ID');
                const restored = readBundle(pilot, spec.reuseReleaseId);
                assert(restored.version < priorBundle.version &&
                    prior.scripts.some(row => stableJson(row) === stableJson(descriptor(restored, origin))), '回滚只能复用已发布旧 bundle');
                planned.set(spec.pilot, restored);
                continue;
            }
            assert(Object.keys(spec).length === 3, '新脚本只接受试点、releaseId 和 version');
            const maxVersion = Math.max(0, ...prior.scripts.filter(row =>
                row.scriptKey === scriptKey(pilot) && row.releaseId !== spec.releaseId).map(row => row.version));
            assert(spec.version > maxVersion, '脚本版本必须高于已发布的历史版本');
            const entry = generateBundle(pilot, spec, automatic?.mku?.bytes ?? readParser(pilot.filename), seal);
            assert(!newArtifacts.has(spec.releaseId), '同批 release ID 重复');
            const installed = optionalBytes(stagePath(out, bundlePath(spec.releaseId)), maxBundleBytes);
            // 中断重试只复用逐字节相同的已写入文件。
            if (installed) assert(installed.equals(entry.bytes), '不可变 release ID 已被占用');
            else newArtifacts.set(spec.releaseId, entry);
            planned.set(spec.pilot, entry.bundle);
        }

        const catalog = {
            version: 3, revision,
            schools: mergeRows(previous?.schools, baseline.schools, ...additions.map(source => source.schools)),
            adapters: mergeRows(previous?.adapters, baseline.adapters, ...additions.map(source =>
                source.adapters.map(row => displayOnly(row, undefined, Boolean(automatic))))),
        };
        if (automatic) applyAutomaticProjection(catalog, automatic, previous);
        for (const id of withdrawn) {
            catalog.adapters = catalog.adapters.map(adapter => pilots[id].ids.includes(adapter.id)
                ? displayOnly(adapter, 'unavailable') : adapter);
        }
        const sources = [baseline, ...additions];
        for (const [id, bundle] of planned) {
            const pilot = pilots[id];
            assert(pilot.ids.every(adapterId => catalog.adapters.some(adapter => adapter.id === adapterId)), '批准的试点入口不齐');
            for (const row of sources.flatMap(source => source.adapters)) {
                if (pilot.ids.includes(row.id) && ['scriptKey', 'releaseId', 'sha256'].some(field => row[field] != null)) {
                    assertPin(row, bundle);
                }
            }
            catalog.adapters = catalog.adapters.map(adapter => pilot.ids.includes(adapter.id)
                ? activate(adapter, pilot, bundle, baseline.adapters.find(row => row.id === adapter.id)) : adapter);
        }
        if (automatic) catalog.adapters = catalog.adapters.map(adapter => adapter.id === 'mku-web' && adapter.captureRecipe ?
            activeMkuSources(adapter, automatic.mku, planned.has('MKU_01')) : adapter);
        for (const row of catalog.adapters) {
            if (!row.captureRecipe) continue;
            const id = Object.keys(pilots).find(name => pilots[name].ids.includes(row.id));
            const pilot = pilots[id];
            const bundle = planned.get(id) ?? current.get(id);
            assert(pilot && bundle, '仅允许显式批准的两个试点声明 recipe');
            assertPin(row, bundle);
            requirePilotAdapter(row, pilot);
        }
        if (expiresAt !== undefined || catalog.adapters.some(row => row.captureRecipe != null)) {
            catalog.expiresAt = releaseExpiry(expiresAt, Date.now());
        }
        if (automatic && previous && !planned.size && !signedRowsChanged(catalog, previous) &&
            (!previous.expiresAt || Date.parse(previous.expiresAt) > Date.now() + 2 * 24 * 60 * 60 * 1000)) {
            return automaticResult(automatic, previous, previous.revision, [], false);
        }
        validateFields(catalog, 3);
        const payload = jsonBytes(catalog);
        // Base64 长度可从载荷和 RSA 模数算出，写脚本前检查 Android 的信封上限。
        const proofBytes = Math.ceil(key.asymmetricKeyDetails.modulusLength / 8);
        assert(4 * (Math.ceil(payload.length / 3) + Math.ceil(proofBytes / 3)) + 64 <= maxFeedBytes, '目录信封超限');

        if (planned.size) {
            const manifest = auditManifest(revision, origin, planned, prior.scripts, seal);
            const notice = readBytes(path.join(__dirname, 'LICENSE.upstream.txt'));
            atomicWrite(stagePath(out, noticePath), notice);
            for (const entry of newArtifacts.values()) installBundle(out, entry);
            atomicWrite(targetManifest, manifest);
        }
        const envelope = jsonBytes({ alg: algorithm, payload: payload.toString('base64'), signature: seal.sign(payload) });
        assert(envelope.length <= maxFeedBytes, '目录信封超限');
        readFeed(envelope, seal);
        atomicWrite(targetFeed, envelope);
        if (automatic) return automaticResult(automatic, catalog, previous?.revision ?? 0, [...newArtifacts.keys()], planned.size > 0);
        return { revision, releases: [...planned.values()].map(pinFor), withdrawals, schools: catalog.schools.length,
            adapters: catalog.adapters.length, ...(catalog.expiresAt ? { expiresAt: catalog.expiresAt } : {}) };
    });
}

/** 已签发包的原始出处用于后续更新和诊断。来源筛选只读本轮验证的活跃出处。 */
function issuanceSource(adapter) {
    if (!adapter?.captureRecipe) return null;
    if (adapter.issuedSource?.releaseId === adapter.releaseId) return adapter.issuedSource;
    if (!adapter.sourceRepository || !adapter.sourceRevision) return null;
    return { repository: adapter.sourceRepository, revision: adapter.sourceRevision, releaseId: adapter.releaseId };
}

function activeMkuSources(adapter, selected, newPin) {
    const active = { ...adapter };
    for (const field of provenanceFields) delete active[field];
    const issuance = newPin ? { repository: selected.provenance.sourceRepository, revision: selected.provenance.sourceRevision,
        releaseId: adapter.releaseId } : issuanceSource(adapter) ?? (selected ? {
        repository: selected.provenance.sourceRepository, revision: selected.provenance.sourceRevision, releaseId: adapter.releaseId,
    } : null);
    if (issuance) active.issuedSource = issuance;
    if (!selected) return { ...active, sourceRepositories: [] };
    const provenance = selected.provenance;
    const revision = adapter.sourceRepository === provenance.sourceRepository && adapter.sourceRevision && !newPin ? adapter.sourceRevision :
        issuance?.repository === provenance.sourceRepository ? issuance.revision : provenance.sourceRevision;
    return { ...active, ...provenance, sourceRevision: revision };
}

/** 同一可执行入口仅选一种制品。相同的纯解析制品可以保留双方来源。 */
function selectAutomaticMku(automatic, prior) {
    if (prior?.status === 'unavailable') {
        for (const { assessment } of automatic.mkuCandidates) {
            Object.assign(assessment, { verification: 'PENDING', reason: 'EXPLICIT_WITHDRAWAL' });
            delete assessment.verifiedDigest;
        }
        return;
    }
    const available = automatic.mkuCandidates;
    const ownedBy = issuanceSource(prior)?.repository;
    const selected = ownedBy ? available.find(row => row.provenance.sourceRepository === ownedBy) ??
        available.find(row => row.digest === prior.sha256) : available.find(row => row.assessment.source === 'qingyu') ?? available[0];
    const shared = selected ? available.filter(row => row.digest === selected.digest) : [];
    for (const row of available) {
        if (!shared.includes(row)) row.assessment.reason = 'CLIENT_VARIANT_UNSUPPORTED';
    }
    if (selected) automatic.mku = { ...selected, shared, provenance: { ...selected.provenance,
        sourceRepositories: shared.map(row => row.provenance.sourceRepository) } };
}

/** 保留已签发轨道。外部新增入口和独立变体只开放展示。 */
function applyAutomaticProjection(catalog, automatic, previous) {
    const draft = new Map(automatic.draft.adapters.filter(row => row.sourceRepository).map(row => [row.id, row]));
    const prior = new Map(previous?.adapters.map(row => [row.id, row]) ?? []);
    const sharedIds = new Set(automatic.mku?.shared.flatMap(row => [row.target.id, `mku-web-${row.assessment.source}`]) ?? []);
    catalog.adapters = catalog.adapters.filter(row => row.id === 'mku-web' || !sharedIds.has(row.id));
    catalog.adapters = catalog.adapters.map(row => {
        const candidate = draft.get(row.id);
        if (!candidate || prior.get(row.id)?.captureRecipe) return row;
        return displayOnly(candidate, 'pending', true);
    });
    if (automatic.mku || prior.get('mku-web')?.captureRecipe) {
        for (const row of automatic.rows) {
            if (row.recordId !== `${row.source}/resources/MKU/MKU_01` || !row.adapterIds.includes('mku-web') ||
                automatic.mku?.shared.some(candidate => candidate.assessment === row)) continue;
            const id = `mku-web-${row.source}`;
            if (catalog.adapters.some(adapter => adapter.id === id)) continue;
            const base = automatic.draft.adapters.find(adapter => adapter.id === 'mku-web');
            catalog.adapters.push(displayOnly({ ...base, id, sourceRepository: row.repository,
                sourceRevision: row.observedRevision }, 'pending', true));
        }
    }
}

/** 仅仓库头前移且展示内容相同，不生成新签发修订。 */
function signedRowsChanged(catalog, previous) {
    const comparable = value => ({ schools: value.schools, adapters: value.adapters.map(row => {
        if (!row.sourceRepository || row.captureRecipe) return row;
        const { sourceRevision, entryCheckedOn, evidenceUrl, ...display } = row;
        return display;
    }) });
    return stableJson(comparable(catalog)) !== stableJson(comparable(previous));
}

/** 区分本地签发、实际分发和最近一次已签发的可用来源。 */
function automaticResult(automatic, catalog, expectedRevision, releaseIds, manifestChanged) {
    const activeMku = catalog.adapters.find(row => row.id === 'mku-web' && row.captureRecipe);
    const candidates = automatic.rows.map(row => {
        if (!activeMku || row.recordId !== `${row.source}/resources/MKU/MKU_01`) return row;
        if (row.verification !== 'PASSED' || row.verifiedDigest !== activeMku.sha256 ||
            !activeMku.sourceRepositories?.includes(row.repository)) {
            const issued = issuanceSource(activeMku);
            return issued?.repository !== row.repository ? row : { ...row, previouslyIssuedRevision: issued.revision,
                previouslyIssuedDigest: activeMku.sha256, previousReleaseId: issued.releaseId };
        }
        const issuedRevision = activeMku.sourceRepository === row.repository ? activeMku.sourceRevision : null;
        return { ...row, issuedRevision, issuedDigest: activeMku.sha256, releaseId: activeMku.releaseId };
    });
    const sources = automatic.sources.map(row => {
        const entries = candidates.filter(candidate => candidate.source === row.source);
        const verifiedRevision = entries.find(candidate => candidate.verification === 'PASSED')?.observedRevision;
        const reason = entries.length === 0 ? 'NO_CANDIDATES' : !verifiedRevision ? 'PENDING_VALIDATION' :
            entries.some(candidate => candidate.reason) ? 'SOME_CANDIDATES_PENDING' : null;
        return { repository: row.repository, seenRevision: row.revision, ...(verifiedRevision ? { verifiedRevision } : {}),
            ...(reason ? { reason } : {}) };
    });
    return { expectedRevision, revision: catalog.revision, releaseIds, manifestChanged, sources, candidates };
}

/** 审计清单记录本地已发布的历史包，运行授权来自独立的签名目录。 */
function auditManifest(revision, origin, planned, history, seal) {
    const manifests = [...planned.values()].map(bundle => descriptor(bundle, origin));
    const descriptors = new Map(manifests.map(row => [row.releaseId, row]));
    for (const row of history) {
        assert(segment(row.releaseId) && positive(row.version) && row.bundleUrl === `${origin}/${bundlePath(row.releaseId)}`,
            '旧 manifest 的发布 ID 或静态路径无效');
        const replacement = descriptors.get(row.releaseId);
        assert(!replacement || stableJson(row) === stableJson(replacement), 'manifest 中的 release ID 冲突');
        if (!replacement) descriptors.set(row.releaseId, row);
    }
    const payload = { manifestVersion: revision, generatedAt: Date.now(), minClientVersionCode: 0, scripts: [...descriptors.values()] };
    const document = jsonBytes({ ...payload, alg: algorithm, signature: seal.sign(Buffer.from(stableJson(payload))) });
    assert(document.length <= maxBundleBytes, 'manifest 超过大小限制');
    decodeDocument(document, seal);
    return document;
}

if (require.main === module) {
    try {
        const [command, configFile, extra] = process.argv.slice(2);
        assert(command === 'prepare' && configFile && !extra, '用法为 release.cjs prepare <本地配置 JSON>');
        const config = readDocument(readBytes(configFile));
        const { out, origin, revision, approvals, withdrawals, expiresAt, catalogPath, draftPath, signingKeyFile, fixtureOnly } = config;
        const scratch = fs.realpathSync(path.resolve(__dirname, '../../../../.codex_tmp'));
        const stageParent = fs.realpathSync(path.dirname(path.resolve(out)));
        const stage = path.join(stageParent, path.basename(path.resolve(out)));
        assert(stage.startsWith(scratch + path.sep) && (!fs.existsSync(stage) || fs.realpathSync(stage) === stage),
            '输出须为 .codex_tmp 下的本地暂存目录');
        const key = crypto.createPrivateKey(readBytes(signingKeyFile, 16 * 1024));
        console.log(JSON.stringify(prepareRelease({ out: stage, origin, revision, approvals, withdrawals, expiresAt,
            catalogPath, draftPath, key, fixtureOnly })));
    } catch (error) {
        console.error(error instanceof assert.AssertionError ? error.message : '发行候选生成失败，请核对输入文件与暂存权限。');
        process.exitCode = 1;
    }
}

module.exports = { prepareRelease, feedPath, manifestPath, bundlePath, readFeed, signer, decodeDocument, stagePath };
