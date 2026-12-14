'use strict';

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const { generateKeyPairSync, randomUUID, sign, verify } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');
const { feedPath, manifestPath, bundlePath } = require('./release.cjs');

const { privateKey: key, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const origin = 'https://localhost:44981';
const qadir = path.resolve(__dirname, '../../../../.codex_tmp');
fs.mkdirSync(qadir, { recursive: true });
const out = fs.mkdtempSync(path.join(qadir, 'school-upstream-b-static-'));
const source = path.resolve(__dirname, '../../../../app/src/main/assets/school-directory/directory.json');
const baseline = JSON.parse(fs.readFileSync(source, 'utf8'));
const mku = { pilot: 'MKU_01', releaseId: 'mku-test-1', version: 1 };
const cug = { pilot: 'CUG_01', releaseId: 'cug-test-1', version: 1 };
const mkRow = baseline.adapters.find(row => row.id === 'mku-web');

/** 经实际 CLI 生成可由 Android 读取的制品，验收目录内只保留一次性公开验证材料。 */
function cli(spec, expectedError) {
    const input = fs.mkdtempSync(path.join(out, '.cli-'));
    const signingKeyFile = path.join(input, 'temporary.pem');
    const config = path.join(input, 'request.json');
    try {
        fs.writeFileSync(signingKeyFile, key.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });
        fs.writeFileSync(config, JSON.stringify({ origin, signingKeyFile, ...spec }));
        const run = spawnSync(process.execPath, [path.join(__dirname, 'release.cjs'), 'prepare', config], { encoding: 'utf8' });
        if (expectedError) {
            assert.equal(run.status, 1, run.stderr);
            assert.match(run.stderr, expectedError);
            return;
        }
        assert.equal(run.status, 0, run.stderr);
        return JSON.parse(run.stdout);
    } finally {
        if (fs.existsSync(config)) fs.unlinkSync(config);
        if (fs.existsSync(signingKeyFile)) fs.unlinkSync(signingKeyFile);
        fs.rmdirSync(input);
    }
}

function readFeed(stage) {
    const bytes = fs.readFileSync(path.join(stage, feedPath));
    const envelope = JSON.parse(bytes);
    const payload = Buffer.from(envelope.payload, 'base64');
    assert(verify('RSA-SHA256', payload, publicKey, Buffer.from(envelope.signature, 'base64')));
    return { bytes, catalog: JSON.parse(payload) };
}

test('默认仅签发 MKU，保留原八校和附加资料，CUG 仍为待核实', () => {
    const stage = path.join(out, 'default');
    const draftPath = path.join(out, 'catalog-draft.json');
    const extra = { ...mkRow, id: 'new-candidate', status: 'trial', captureOrigins: mkRow.loginOrigins,
        capturePathPrefixes: ['/jsxsd'], scriptKey: 'forged', releaseId: 'foreign', sha256: '0'.repeat(64),
        captureRecipe: { kind: 'foreign' } };
    const baselineTrial = baseline.adapters.find(row => row.mode === 'web' && row.status === 'trial');
    const draftRows = baseline.adapters.map(row => row.id === baselineTrial.id ? { ...row, status: 'unavailable' } : row);
    fs.writeFileSync(draftPath, JSON.stringify({ ...baseline, adapters: [...draftRows, extra] }));
    cli({ out: stage, revision: 1, approvals: [cug] }, /只.*夹具/);
    cli({ out: stage, revision: 1, approvals: [mku], draftPath });
    const { catalog } = readFeed(stage);
    assert.equal(catalog.version, 3);
    assert.deepEqual(catalog.schools, baseline.schools);
    assert.deepEqual(catalog.adapters.find(row => row.id === baselineTrial.id), baselineTrial);
    const row = catalog.adapters.find(row => row.id === 'new-candidate');
    assert.equal(row.status, 'pending');
    assert.deepEqual(row.captureOrigins, []);
    assert.deepEqual(row.loginOrigins, []);
    for (const field of ['loginUrl', 'scriptKey', 'releaseId', 'sha256', 'captureRecipe']) assert(!Object.hasOwn(row, field));
    assert.equal(catalog.adapters.find(row => row.id === 'mku-web').status, 'trial');
    const remaining = Date.parse(catalog.expiresAt) - Date.now();
    assert(remaining > 6 * 86400000 && remaining <= 7 * 86400000);
    for (const row of catalog.adapters.filter(row => ['cug-nanwangshan-ug', 'cug-weilaicheng-ug'].includes(row.id))) {
        assert.equal(row.status, 'pending');
        assert.equal(row.captureRecipe, undefined);
        assert.equal(row.releaseId, undefined);
    }
    const actualDraft = process.env.DAWN_UPSTREAM_CATALOG_DRAFT;
    if (actualDraft) {
        const stagedDraft = path.join(out, 'with-source-candidates');
        const result = cli({ out: stagedDraft, revision: 1, approvals: [mku], draftPath: actualDraft });
        const upstream = JSON.parse(fs.readFileSync(actualDraft, 'utf8'));
        const expected = new Set([...baseline.adapters, ...upstream.adapters].map(row => row.id));
        assert.equal(result.adapters, expected.size);
        assert.deepEqual(new Set(readFeed(stagedDraft).catalog.adapters.map(row => row.id)), expected);
        console.log(`上游实稿合并 ${result.schools} 校 ${result.adapters} 个入口`);
    }
});

test('静态包先可用，切换、回滚和单独撤回保留历史不可变包', () => {
    const stage = path.join(out, 'one');
    const config = { out: stage, fixtureOnly: true };
    cli({ ...config, revision: 1, approvals: [cug, mku] });
    const first = readFeed(stage);
    const firstManifest = fs.readFileSync(path.join(stage, manifestPath));
    assert.equal(first.catalog.adapters.filter(row => row.captureRecipe).length, 3);
    const firstMkuBundle = path.join(stage, bundlePath(mku.releaseId));
    const originalBundle = fs.readFileSync(firstMkuBundle);

    cli({ ...config, revision: 1, approvals: [mku] }, /修订必须递增/);
    cli({ ...config, revision: 2, approvals: [{ ...mku, releaseId: 'mku-other-1' }] }, /脚本版本必须/);
    assert.deepEqual(readFeed(stage).bytes, first.bytes);
    const newMku = { ...mku, releaseId: 'mku-test-2', version: 2 };
    const badDraft = path.join(out, 'bad-pin.json');
    const bad = structuredClone(baseline);
    Object.assign(bad.adapters.find(row => row.id === 'mku-web'), {
        captureOrigins: ['https://jwgl.mku.edu.cn'], scriptKey: 'mismatch', releaseId: mku.releaseId, sha256: '0'.repeat(64),
    });
    fs.writeFileSync(badDraft, JSON.stringify(bad));
    cli({ ...config, revision: 2, approvals: [newMku], draftPath: badDraft }, /pin/);
    assert(!fs.existsSync(path.join(stage, bundlePath(newMku.releaseId))));

    cli({ ...config, revision: 2, approvals: [newMku] });
    const second = readFeed(stage);
    assert.equal(second.catalog.adapters.find(row => row.id === 'mku-web').releaseId, newMku.releaseId);
    assert.deepEqual(fs.readFileSync(firstMkuBundle), originalBundle);
    const secondBundle = fs.readFileSync(path.join(stage, bundlePath(newMku.releaseId)));
    for (const afterManifest of [false, true]) {
        const retry = path.join(out, afterManifest ? 'after-manifest' : 'after-bundle');
        fs.cpSync(stage, retry, { recursive: true });
        fs.writeFileSync(path.join(retry, feedPath), first.bytes);
        if (!afterManifest) fs.writeFileSync(path.join(retry, manifestPath), firstManifest);
        cli({ ...config, out: retry, revision: 2, approvals: [newMku] });
        assert.equal(readFeed(retry).catalog.revision, 2);
        assert.deepEqual(fs.readFileSync(path.join(retry, bundlePath(newMku.releaseId))), secondBundle);
    }
    const rollback = [{ pilot: 'MKU_01', reuseReleaseId: mku.releaseId }];
    const altered = JSON.parse(originalBundle);
    delete altered.bundleAlg;
    delete altered.bundleSignature;
    altered.dependencies = [{ name: 'other.js' }];
    const canonical = JSON.stringify(sortKeys(altered));
    const rejected = JSON.stringify({ ...altered, bundleAlg: 'rsa-sha256',
        bundleSignature: sign('RSA-SHA256', Buffer.from(canonical), key).toString('base64') });
    fs.writeFileSync(firstMkuBundle, rejected);
    fs.writeFileSync(path.join(out, 'signed-extra-dependency.json'), rejected);
    fs.writeFileSync(path.join(out, 'invalid-bundle-signature.json'), JSON.stringify({ ...altered, dependencies: [], bundleAlg: 'rsa-sha256',
        bundleSignature: sign('RSA-SHA256', Buffer.alloc(0), key).toString('base64') }));
    cli({ ...config, revision: 3, approvals: rollback }, /不能声明外部依赖/);
    assert.deepEqual(readFeed(stage).bytes, second.bytes);
    fs.writeFileSync(firstMkuBundle, originalBundle);
    cli({ ...config, revision: 3, approvals: rollback });
    const rolledBack = readFeed(stage);
    assert.equal(rolledBack.catalog.revision, 3);
    assert.equal(rolledBack.catalog.adapters.find(row => row.id === 'mku-web').releaseId, mku.releaseId);
    const audit = fs.readFileSync(path.join(stage, manifestPath));
    const result = cli({ ...config, revision: 4, withdrawals: ['MKU_01'] });
    assert.deepEqual(result.releases, []);
    const revoked = readFeed(stage).catalog;
    assert.equal(revoked.revision, 4);
    const retired = revoked.adapters.find(row => row.id === 'mku-web');
    assert.equal(retired.status, 'unavailable');
    assert.deepEqual(retired.captureOrigins, []);
    for (const field of ['loginUrl', 'scriptKey', 'releaseId', 'sha256', 'captureRecipe']) assert(!Object.hasOwn(retired, field));
    assert.deepEqual(fs.readFileSync(firstMkuBundle), originalBundle);
    assert.deepEqual(fs.readFileSync(path.join(stage, bundlePath(newMku.releaseId))), secondBundle);
    assert.deepEqual(fs.readFileSync(path.join(stage, manifestPath)), audit);
    const scripts = JSON.parse(audit).scripts;
    assert.equal(scripts.length, 3);
    assert(scripts.every(row => row.bundleUrl === `${origin}/${bundlePath(row.releaseId)}`));

    // 撤回前旧包自身损坏时，仍可签发撤回。
    const broken = path.join(out, 'broken-old');
    fs.cpSync(stage, broken, { recursive: true });
    fs.writeFileSync(path.join(broken, feedPath), rolledBack.bytes);
    fs.writeFileSync(path.join(broken, bundlePath(mku.releaseId)), rejected);
    cli({ ...config, out: broken, revision: 4, withdrawals: ['MKU_01'] });

    fs.writeFileSync(path.join(out, 'public.pem'), publicKey.export({ type: 'spki', format: 'pem' }));
    fs.writeFileSync(path.join(out, 'upstream-revision-1.json'), first.bytes);
    fs.writeFileSync(path.join(out, 'upstream-revision-2.json'), second.bytes);
    fs.writeFileSync(path.join(out, 'upstream-revision-3.json'), rolledBack.bytes);
    console.log(`HTTPS 验收输入 ${out}`);
});

test('只接管已退出进程持有的暂存锁', () => {
    const lockName = '.upstream-release.lock';
    const live = path.join(out, 'live');
    fs.mkdirSync(path.join(live, lockName), { recursive: true });
    const liveHolder = path.join(live, lockName, 'holder.json');
    const liveProof = JSON.stringify({ pid: process.pid, token: randomUUID() });
    fs.writeFileSync(liveHolder, liveProof);
    cli({ out: live, revision: 1, approvals: [mku] }, /存活或无法核实/);
    assert.equal(fs.readFileSync(liveHolder, 'utf8'), liveProof);
    assert(!fs.existsSync(path.join(live, feedPath)));

    const noHolder = path.join(out, 'unknown');
    const emptyGate = path.join(noHolder, lockName);
    fs.mkdirSync(emptyGate, { recursive: true });
    cli({ out: noHolder, revision: 1, approvals: [mku] }, /暂存/);
    assert.deepEqual(fs.readdirSync(emptyGate), []);

    const dead = path.join(out, 'dead');
    const token = randomUUID();
    const gate = path.join(dead, lockName);
    fs.mkdirSync(gate, { recursive: true });
    const exited = spawnSync(process.execPath, ['-e', 'process.stdout.write(String(process.pid))'], { encoding: 'utf8' });
    assert.equal(exited.status, 0);
    const deadProof = JSON.stringify({ pid: Number(exited.stdout), token });
    fs.writeFileSync(path.join(gate, 'holder.json'), deadProof);
    cli({ out: dead, revision: 1, approvals: [mku] });
    assert.equal(fs.readFileSync(path.join(dead, `.upstream-abandoned-${token}`, 'holder.json'), 'utf8'), deadProof);
    assert(!fs.existsSync(gate));
    assert.equal(readFeed(dead).catalog.revision, 1);
});

test('签名前校验 Android 领域边界及明确有效期', () => {
    const stage = path.join(out, 'schema');
    const catalogPath = path.join(out, 'schema-v2.json');
    const accepted = { ...mkRow, id: 'campus-boundary', campus: '甲'.repeat(160) };
    const absent = { ...accepted, id: 'campus-null', campus: null };
    const config = { out: stage, revision: 1, approvals: [mku], catalogPath };
    for (const [invalid, message] of [
        [{ campus: '甲'.repeat(161) }, /campus/], [{ provider: 'q'.repeat(81) }, /provider/],
        [{ name: 'a'.repeat(161) }, /name/], [{ supports: ['a'.repeat(121)] }, /supports/],
        [{ studentType: {} }, /studentType/], [{ loginOrigins: {} }, /loginOrigins/],
        [{ supportNote: '说明\u007f' }, /supportNote/], [{ scriptKey: null }, /scriptKey/],
    ]) {
        fs.writeFileSync(catalogPath, JSON.stringify({ ...baseline, adapters: [...baseline.adapters, { ...accepted, ...invalid }] }));
        cli(config, message);
        assert(!fs.existsSync(path.join(stage, bundlePath(mku.releaseId))));
    }
    fs.writeFileSync(catalogPath, JSON.stringify({ ...baseline, adapters: [...baseline.adapters, accepted, absent] }));
    for (const expiresAt of [null, '2026-02-30T00:00:00Z', new Date(0).toISOString(), new Date(Date.now() + 8 * 86400000).toISOString()]) {
        cli({ ...config, expiresAt }, /expiresAt|日期/);
        assert(!fs.existsSync(path.join(stage, bundlePath(mku.releaseId))));
    }
    const expiresAt = new Date(Date.now() + 2 * 3600000).toISOString();
    cli({ ...config, expiresAt });
    const { catalog } = readFeed(stage);
    assert.equal(catalog.expiresAt, expiresAt);
    assert.equal(catalog.adapters.find(row => row.id === accepted.id).campus, accepted.campus);
    assert.equal(catalog.adapters.find(row => row.id === absent.id).campus, null);
});

/** 使用独立键排序给畸形 bundle 签名，确认依赖检查在验签成功后仍执行。 */
function sortKeys(value) {
    if (Array.isArray(value)) return value.map(sortKeys);
    if (!value || typeof value !== 'object') return value;
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, sortKeys(value[key])]));
}
