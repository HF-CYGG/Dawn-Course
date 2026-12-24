'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const { once } = require('node:events');
const path = require('node:path');
const { test } = require('node:test');
const { fixedOrigin } = require('./automatic-candidates.cjs');
const { distribute } = require('./distribute.cjs');
const { prepareRelease, readFeed, signer, feedPath, manifestPath, bundlePath } = require('./release.cjs');

const { privateKey: key } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
const scratch = path.resolve(__dirname, '../../../../.codex_tmp');
const baseline = path.resolve(__dirname, '../../../../app/src/main/assets/school-directory/directory.json');
const token = 'local-fixture-administrator-token';
const repository = 'Mutx163/qingyu_warehouse';
const shiguangRepository = 'ShiGuangSchedule/shiguang_warehouse';
const relative = 'resources/MKU/mku.js';
const upstreamRecord = 'qingyu/resources/MKU/MKU_01';

function fixture(source, revision = 'a'.repeat(40), shiguang) {
    fs.mkdirSync(scratch, { recursive: true });
    const root = fs.mkdtempSync(path.join(scratch, 'school-upstream-auto-'));
    const candidateRoot = path.join(root, 'candidate');
    const assetPath = path.join(candidateRoot, 'assets/qingyu', relative);
    fs.mkdirSync(path.dirname(assetPath), { recursive: true });
    const digest = crypto.createHash('sha256').update(source).digest('hex');
    fs.writeFileSync(assetPath, source);
    fs.copyFileSync(baseline, path.join(candidateRoot, 'catalog-draft.json'));
    const sources = {
        shiguang: { source: 'shiguang', repository: 'ShiGuangSchedule/shiguang_warehouse', commit: 'b'.repeat(40) },
        qingyu: { source: 'qingyu', repository, commit: revision },
    };
    const assets = { [`qingyu/${relative}`]: { source: 'qingyu', repository, commit: revision, relativePath: relative,
        kind: 'browser-script-source', sha256: digest, bytes: source.length } };
    const adapters = {
        [upstreamRecord]: { source: 'qingyu', upstreamSchoolId: 'MKU', upstreamAdapterId: 'MKU_01',
            schoolId: 'minnan-university-of-science-and-technology', catalogAdapterIds: ['mku-web'],
            scriptPath: relative, scriptSha256: digest, timeSchemesSha256: null },
        'shiguang/resources/CUG/CUG_01': { source: 'shiguang', upstreamSchoolId: 'CUG', upstreamAdapterId: 'CUG_01',
            schoolId: 'china-university-of-geosciences-wuhan', catalogAdapterIds: ['cug-nanwangshan-ug'], scriptSha256: 'b'.repeat(64) },
    };
    if (shiguang) {
        const asset = path.join(candidateRoot, 'assets/shiguang', relative);
        fs.mkdirSync(path.dirname(asset), { recursive: true });
        fs.writeFileSync(asset, shiguang);
        const sha256 = crypto.createHash('sha256').update(shiguang).digest('hex');
        assets[`shiguang/${relative}`] = { ...assets[`qingyu/${relative}`], ...sources.shiguang, sha256, bytes: shiguang.length };
        adapters['shiguang/resources/MKU/MKU_01'] = { ...adapters[upstreamRecord], source: 'shiguang', scriptSha256: sha256 };
    }
    fs.writeFileSync(path.join(candidateRoot, 'inventory.json'), JSON.stringify({ version: 1, sources, assets, adapters }));
    return { root, candidateRoot, assetPath };
}

function fakeService({ rejectReport, corruptDownload = false } = {}) {
    const state = new Map();
    const posts = [];
    const checks = [];
    async function transport(url, options) {
        const parsed = new URL(url);
        const relative = parsed.pathname.slice(1);
        assert.equal(parsed.origin, fixedOrigin);
        assert.equal(options.redirect, 'error');
        if (options.method !== 'POST') {
            assert(!options.headers?.Authorization);
            const value = state.get(relative);
            if (corruptDownload && relative === feedPath && value && posts.length) return new Response('{}');
            return value ? new Response(value) : new Response(null, { status: 404 });
        }
        assert.equal(options.headers.Authorization, `Bearer ${token}`);
        assert.equal(options.headers['Content-Type'], 'application/json');
        const body = JSON.parse(options.body);
        const previous = state.get(feedPath);
        const seal = signer(key);
        if (relative === 'api/v1/scripts/upstream/download-check') {
            assert.deepEqual(Object.keys(body).sort(), ['revision', 'status']);
            assert.equal(body.revision, readFeed(Buffer.from(previous), seal).revision);
            checks.push(body);
            if (rejectReport instanceof Error) throw rejectReport;
            return rejectReport ? new Response(null, { status: rejectReport }) : Response.json({ data: { revision: body.revision } });
        }
        assert.equal(relative, 'api/v1/scripts/upstream/publish');
        assert.equal(body.expectedRevision, previous ? readFeed(Buffer.from(previous), seal).revision : 0);
        const catalog = readFeed(Buffer.from(body.catalog), seal);
        for (const { releaseId, content } of body.bundles) {
            assert(!state.has(bundlePath(releaseId)));
            state.set(bundlePath(releaseId), content);
        }
        if (body.manifest) state.set(manifestPath, body.manifest);
        state.set(feedPath, body.catalog);
        posts.push(body);
        return Response.json({ data: { revision: catalog.revision } });
    }
    return { posts, checks, transport };
}

test('未知实现不执行，目录只发布展示并单独记录回环限制和下载结果', async () => {
    const { root, candidateRoot } = fixture(Buffer.from('throw new Error("raw upstream must never execute")'));
    const service = fakeService();
    const out = path.join(root, 'stage');
    const result = await distribute({ candidateRoot, out, key, token, transport: service.transport });
    assert.equal(result.downloadCheck, 'PASSED');
    assert.equal(result.revision, 1);
    assert.equal(service.posts[0].bundles.length, 0);
    assert.equal(service.posts[0].sources[1].verifiedRevision, undefined);
    assert.equal(result.candidates.find(row => row.recordId === upstreamRecord).reason, 'UPSTREAM_SHAPE_UNSUPPORTED');
    assert(result.candidates.some(row => row.reason === 'LOOPBACK_ONLY'));
    const second = await distribute({ candidateRoot, out: path.join(root, 'retry'), key, token, transport: service.transport });
    assert.equal(second.revision, result.revision);
    assert.equal(service.posts[0].catalog, service.posts[1].catalog);
    assert.equal(service.posts[1].manifest, null);
    assert.deepEqual(service.checks, [{ revision: 1, status: 'passed' }, { revision: 1, status: 'passed' }]);
});

test('服务端确认与公开下载不一致时保留真实失败阶段', async () => {
    const { root, candidateRoot } = fixture(Buffer.from('const unknown = 1;'));
    const service = fakeService({ corruptDownload: true, rejectReport: 409 });
    const out = path.join(root, 'stage');
    await assert.rejects(distribute({ candidateRoot, out, key, token, transport: service.transport }), /PUBLIC_DOWNLOAD_CHECK_FAILED/);
    const snapshot = JSON.parse(fs.readFileSync(path.join(out, 'distribution.json')));
    assert.equal(snapshot.distribution, 'PUBLISHED');
    assert.equal(snapshot.downloadCheck, 'FAILED');
    assert.equal(snapshot.downloadCheckReport, 'FAILED');
    assert.equal(snapshot.downloadCheckReportReason, 'DOWNLOAD_CHECK_REPORT_CONFLICT');
    assert.deepEqual(service.checks, [{ revision: 1, status: 'failed' }]);
});

test('公开下载通过与回报传输失败各自落盘', async () => {
    const { root, candidateRoot } = fixture(Buffer.from('const unknown = 1;'));
    const service = fakeService({ rejectReport: new Error('synthetic network failure') });
    const out = path.join(root, 'stage');
    await assert.rejects(distribute({ candidateRoot, out, key, token, transport: service.transport }), /DOWNLOAD_CHECK_REPORT_FAILED/);
    const snapshot = JSON.parse(fs.readFileSync(path.join(out, 'distribution.json')));
    assert.equal(snapshot.downloadCheck, 'PASSED');
    assert.equal(snapshot.downloadCheckReport, 'FAILED');
    assert.equal(snapshot.reason, 'DOWNLOAD_CHECK_REPORT_FAILED');
    assert.deepEqual(service.checks, [{ revision: 1, status: 'passed' }]);
});

test('回报使用带专用令牌和修订的真实 HTTP POST', async t => {
    const { root, candidateRoot } = fixture(Buffer.from('const unknown = 1;'));
    const service = fakeService();
    const server = http.createServer(async (request, reply) => {
        try {
            const chunks = [];
            for await (const chunk of request) chunks.push(chunk);
            const response = await service.transport(fixedOrigin + request.url, {
                method: request.method, redirect: 'error',
                headers: { Authorization: request.headers.authorization, 'Content-Type': request.headers['content-type'] },
                body: Buffer.concat(chunks).toString(),
            });
            reply.writeHead(response.status, Object.fromEntries(response.headers));
            reply.end(Buffer.from(await response.arrayBuffer()));
        } catch {
            reply.writeHead(500).end();
        }
    });
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => new Promise(resolve => server.close(resolve)));
    const transport = (url, options) => {
        const remote = new URL(url);
        assert.equal(remote.origin, fixedOrigin);
        assert.equal(options.redirect, 'error');
        return fetch(`http://127.0.0.1:${server.address().port}${remote.pathname}`, options);
    };
    const result = await distribute({ candidateRoot, out: path.join(root, 'stage'), key, token, transport });
    assert.equal(result.downloadCheckReport, 'ACKNOWLEDGED');
    assert.deepEqual(service.checks, [{ revision: 1, status: 'passed' }]);
});

const pinned = process.env.DAWN_UPSTREAM_TEST_CANDIDATE;
test('双源锁定候选的两处作息变化生成新包，坏输入、等效更新及明确撤回保留既有语义', { skip: !pinned }, async () => {
    const source = fs.readFileSync(path.join(pinned, 'assets/qingyu', relative));
    const fixtures = fixture(source);
    const service = fakeService();
    const first = await distribute({ ...fixtures, out: path.join(fixtures.root, 'stage'), key, token, transport: service.transport });
    assert.equal(first.releaseIds.length, 1);
    const firstBundle = JSON.parse(service.posts[0].bundles[0].content);
    assert.equal(firstBundle.script.content.includes('const sectionMinutes = 45;'), true);
    const shifted = Buffer.from(source.toString().replace('MKU_SECTION_MINUTES = 45', 'MKU_SECTION_MINUTES = 50'));
    const secondFixture = fixture(shifted, 'c'.repeat(40));
    const secondOut = path.join(secondFixture.root, 'stage');
    const second = await distribute({ ...secondFixture, out: secondOut, key, token, transport: service.transport });
    const secondBundle = JSON.parse(service.posts[1].bundles[0].content);
    assert.equal(second.revision, first.revision + 1);
    assert.notEqual(secondBundle.script.sha256, firstBundle.script.sha256);
    assert.match(secondBundle.script.content, /const sectionMinutes = 50;/);
    const bad = fixture(Buffer.concat([shifted, Buffer.from('\nthrow 1;')]), 'd'.repeat(40));
    const failure = await distribute({ ...bad, out: path.join(bad.root, 'stage'), key, token, transport: service.transport });
    assert.equal(failure.revision, second.revision + 1);
    const active = failure.candidates.find(row => row.recordId === upstreamRecord);
    assert.equal(active.reason, 'UPSTREAM_SHAPE_UNSUPPORTED');
    assert.equal(active.issuedDigest, undefined);
    assert.equal(active.previouslyIssuedDigest, secondBundle.script.sha256);
    const retained = readFeed(Buffer.from(service.posts.at(-1).catalog), signer(key)).adapters.find(row => row.id === 'mku-web');
    assert.deepEqual(retained.sourceRepositories, []);
    assert.equal(retained.sourceRepository, undefined);
    assert.equal(retained.sha256, secondBundle.script.sha256);
    const equivalent = fixture(shifted, 'e'.repeat(40));
    const unchanged = await distribute({ ...equivalent, out: path.join(equivalent.root, 'stage'), key, token,
        transport: service.transport });
    assert.equal(unchanged.revision, failure.revision + 1);
    assert.equal(unchanged.releaseIds.length, 0);
    const repeat = await distribute({ ...equivalent, out: path.join(equivalent.root, 'retry'), key, token,
        transport: service.transport });
    assert.equal(repeat.revision, unchanged.revision);
    prepareRelease({ out: secondOut, key, origin: fixedOrigin, revision: second.revision + 1, withdrawals: ['MKU_01'] });
    const withdrawn = prepareRelease({ out: secondOut, key, origin: fixedOrigin, candidateRoot: equivalent.candidateRoot });
    assert.equal(withdrawn.revision, second.revision + 1);
    assert.equal(withdrawn.candidates.find(row => row.recordId === upstreamRecord).reason, 'EXPLICIT_WITHDRAWAL');
});

test('两仓 MKU 独立转换，相同制品保留双来源，另一来源的不同制品单列', { skip: !pinned }, () => {
    const qingyu = fs.readFileSync(path.join(pinned, 'assets/qingyu', relative));
    const shiguang = fs.readFileSync(path.join(pinned, 'assets/shiguang', relative));
    const equivalent = fixture(qingyu, 'a'.repeat(40), shiguang);
    const out = path.join(equivalent.root, 'stage');
    // 起点直接使用 Python 投影产物，包含两仓真实入口映射和完整资产清单。
    const shared = prepareRelease({ candidateRoot: pinned, out, origin: fixedOrigin, key });
    assert.equal(shared.releaseIds.length, 1);
    assert.equal(shared.sources.every(row => row.verifiedRevision), true);
    const seal = signer(key);
    const active = () => readFeed(fs.readFileSync(path.join(out, feedPath)), seal).adapters.find(row => row.id === 'mku-web');
    assert.deepEqual(new Set(active().sourceRepositories), new Set([repository, shiguangRepository]));
    const varied = Buffer.from(shiguang.toString().replace('MKU_BREAK_MINUTES = 10', 'MKU_BREAK_MINUTES = 15'));
    const differing = fixture(qingyu, 'a'.repeat(40), varied);
    const separate = prepareRelease({ candidateRoot: differing.candidateRoot, out, origin: fixedOrigin, key });
    assert.equal(separate.releaseIds.length, 0);
    assert.equal(separate.candidates.find(row => row.recordId === 'shiguang/resources/MKU/MKU_01').reason,
        'CLIENT_VARIANT_UNSUPPORTED');
    assert.deepEqual(active().sourceRepositories, [repository]);
    const variant = readFeed(fs.readFileSync(path.join(out, feedPath)), seal).adapters.find(row => row.id === 'mku-web-shiguang');
    assert.equal(variant.status, 'pending');
    assert.equal(variant.scriptKey, undefined);
    const invalidOwner = fixture(Buffer.from('const unsupported = true'), 'c'.repeat(40), varied);
    const retained = prepareRelease({ candidateRoot: invalidOwner.candidateRoot, out, origin: fixedOrigin, key });
    assert.equal(retained.releaseIds.length, 0);
    assert.deepEqual(active().sourceRepositories, []);
    assert.equal(active().issuedSource.repository, repository);
    const stillInvalid = prepareRelease({ candidateRoot: invalidOwner.candidateRoot, out, origin: fixedOrigin, key });
    assert.equal(stillInvalid.revision, retained.revision);
    const restored = prepareRelease({ candidateRoot: pinned, out, origin: fixedOrigin, key });
    assert.equal(restored.releaseIds.length, 0);
    assert(active().sourceRepositories.includes(shiguangRepository));
    const missing = fixture(qingyu);
    const reduced = prepareRelease({ candidateRoot: missing.candidateRoot, out, origin: fixedOrigin, key });
    assert.equal(reduced.releaseIds.length, 0);
    assert.deepEqual(active().sourceRepositories, [repository]);
});

const online = process.env.DAWN_UPSTREAM_TEST_LIVE_CANDIDATE;
test('本轮双源投影按实际数字和结构签发，未知结构只出待验证结果', { skip: !online }, () => {
    fs.mkdirSync(scratch, { recursive: true });
    const out = fs.mkdtempSync(path.join(scratch, 'school-upstream-current-'));
    const inventory = JSON.parse(fs.readFileSync(path.join(online, 'inventory.json')));
    const result = prepareRelease({ candidateRoot: online, out, origin: fixedOrigin, key });
    assert.deepEqual(result.sources.map(row => row.seenRevision).sort(), Object.values(inventory.sources).map(row => row.commit).sort());
    assert.equal(result.candidates.length, Object.keys(inventory.adapters).length);
    const catalog = readFeed(fs.readFileSync(path.join(out, feedPath)), signer(key));
    const active = catalog.adapters.filter(row => row.captureRecipe);
    assert(active.every(row => row.id === 'mku-web'));
    const passed = result.candidates.filter(row => row.verification === 'PASSED');
    if (passed.length) {
        assert.equal(result.releaseIds.length, 1);
        assert.equal(active.length, 1);
        assert.deepEqual(new Set(active[0].sourceRepositories),
            new Set(passed.filter(row => row.verifiedDigest === active[0].sha256).map(row => row.repository)));
        assert(fs.existsSync(path.join(out, bundlePath(result.releaseIds[0]))));
    } else {
        assert.equal(result.releaseIds.length, 0);
        assert.deepEqual(active, []);
    }
    assert(result.candidates.filter(row => row.verification === 'PENDING').every(row => row.reason && !row.issuedDigest));
});
