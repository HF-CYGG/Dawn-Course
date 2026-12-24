'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { fixedOrigin } = require('./automatic-candidates.cjs');
const { prepareRelease, feedPath, manifestPath, bundlePath, readFeed, signer, decodeDocument, stagePath } = require('./release.cjs');
const { readDocument } = require('./schema.cjs');

const payloadLimit = 2 * 1024 * 1024;
const catalogLimit = 512 * 1024;
const publishPath = 'api/v1/scripts/upstream/publish';
const downloadCheckPath = 'api/v1/scripts/upstream/download-check';

/** 只调用客户端固定 HTTPS 服务及专用发布入口，任何重定向都失败。 */
async function request(relative, limit, options = {}, transport = fetch) {
    const reply = await transport(`${fixedOrigin}/${relative}`, {
        ...options, redirect: 'error', signal: AbortSignal.timeout(30_000), cache: 'no-store',
    });
    if (!reply.ok) {
        await reply.body?.cancel();
        return { status: reply.status, bytes: null };
    }
    assert(reply.status === 200 && reply.body, 'HTTPS 返回不完整');
    const declaredLength = reply.headers.get('content-length');
    assert(declaredLength === null || Number(declaredLength) <= limit, 'HTTPS 返回超限');
    let length = 0;
    const chunks = [];
    for await (const chunk of reply.body) {
        length += chunk.length;
        assert(length <= limit, 'HTTPS 返回超限');
        chunks.push(chunk);
    }
    return { status: reply.status, bytes: Buffer.concat(chunks, length) };
}

function readStage(out, relative) {
    return fs.readFileSync(path.join(out, relative));
}

function writeStage(out, relative, bytes) {
    const target = stagePath(out, relative);
    fs.mkdirSync(path.dirname(target), { recursive: true });
    // 写入前已由 stagePath 校验目录段无穿越与软链，避免落盘到暂存树之外。
    fs.writeFileSync(target, bytes, { flag: 'wx' });
}

function activeReleaseIds(catalog) {
    const ids = [...new Set(catalog.adapters.filter(row => row.captureRecipe).map(row => row.releaseId))];
    assert(ids.every(id => typeof id === 'string' && /^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$/.test(id) && !id.includes('..')),
        '现行目录中的包 ID 无效');
    return ids;
}

function post(relative, token, body, transport) {
    return request(relative, 16 * 1024, {
        method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body,
    }, transport);
}

async function verifyPublicDownload(out, catalog, seal, transport) {
    const publicFeed = await request(feedPath, catalogLimit, {}, transport);
    assert(publicFeed.bytes?.equals(catalog), '公开目录下载结果与已签发制品不一致');
    const selected = activeReleaseIds(readFeed(publicFeed.bytes, seal));
    for (const id of selected) {
        const relative = bundlePath(id);
        const downloaded = await request(relative, payloadLimit, {}, transport);
        assert(downloaded.bytes?.equals(readStage(out, relative)), '公开 bundle 下载结果与已签发制品不一致');
    }
    return selected;
}

/** 回报失败不覆盖本地下载结论。发布修订已变化时由服务端拒绝旧回报。 */
async function reportDownloadCheck(revision, status, token, transport) {
    try {
        const response = await post(downloadCheckPath, token, JSON.stringify({ revision, status }), transport);
        if (response.status === 409) return 'DOWNLOAD_CHECK_REPORT_CONFLICT';
        if (response.bytes && readDocument(response.bytes).data?.revision === revision) return null;
    } catch {
        // 传输错误的正文、请求头和认证材料不进入诊断文件。
    }
    return 'DOWNLOAD_CHECK_REPORT_FAILED';
}

/** 恢复当前官方签名状态，CI 缓存和上次清单均不用于分配发布修订。 */
async function seedStage(out, seal, transport) {
    const feed = await request(feedPath, catalogLimit, {}, transport);
    if (feed.status === 404) return;
    assert(feed.bytes, '现行目录读取失败');
    const catalog = readFeed(feed.bytes, seal);
    const ids = activeReleaseIds(catalog);
    const manifest = await request(manifestPath, payloadLimit, {}, transport);
    assert(manifest.bytes || ids.length === 0 && manifest.status === 404, '现行签名审计清单读取失败');
    if (manifest.bytes) {
        const manifestDoc = decodeDocument(manifest.bytes, seal);
        assert(Array.isArray(manifestDoc.scripts), '现行签名审计清单无效');
        writeStage(out, manifestPath, manifest.bytes);
    }
    for (const id of ids) {
        const bundle = await request(bundlePath(id), payloadLimit, {}, transport);
        assert(bundle.bytes, '现行目录引用包读取失败');
        const bundleDoc = decodeDocument(bundle.bytes, seal, 'bundle');
        assert(bundleDoc.releaseId === id && typeof bundleDoc.script?.content === 'string' &&
            bundleDoc.script.alg === 'rsa-sha256', '现行目录引用包签名或元数据无效');
        const scriptBytes = Buffer.from(bundleDoc.script.content);
        const scriptSha256 = crypto.createHash('sha256').update(scriptBytes).digest('hex');
        assert(scriptSha256 === bundleDoc.script.sha256, '现行目录引用包脚本摘要无效');
        seal.verify(scriptBytes, bundleDoc.script.signature);
        const matchingAdapters = catalog.adapters.filter(row => row.captureRecipe && row.releaseId === id);
        assert(matchingAdapters.length > 0 && matchingAdapters.every(row => row.sha256 === scriptSha256),
            '现行目录引用包与目录摘要不一致');
        writeStage(out, bundlePath(id), bundle.bytes);
    }
    writeStage(out, feedPath, feed.bytes);
}

/** 只有自身 POST 和公开下载的证据都成功，才记录制品实际可下载。 */
async function distribute({ candidateRoot, out, key, token, transport = fetch }) {
    assert(typeof token === 'string' && /^[A-Za-z0-9._~+/=-]{24,256}$/.test(token), '专用发布令牌缺失或格式无效');
    const seal = signer(key);
    fs.mkdirSync(out);
    let snapshot = { version: 1, observedAt: new Date().toISOString(), distribution: 'UNCONFIRMED', downloadCheck: 'NOT_RUN',
        downloadCheckReport: 'NOT_RUN' };
    let phase = 'CURRENT_STATE_READ_FAILED';
    try {
        await seedStage(out, seal, transport);
        phase = 'CANDIDATE_BUILD_FAILED';
        const issued = prepareRelease({ candidateRoot, out, origin: fixedOrigin, key });
        snapshot = { ...snapshot, ...issued };
        const catalog = readStage(out, feedPath);
        const manifest = issued.manifestChanged ? readStage(out, manifestPath).toString('utf8') : null;
        const bundles = issued.releaseIds.map(releaseId => ({ releaseId, content: readStage(out, bundlePath(releaseId)).toString('utf8') }));
        const body = JSON.stringify({ expectedRevision: issued.expectedRevision, catalog: catalog.toString('utf8'),
            manifest, bundles, sources: issued.sources });
        assert(Buffer.byteLength(body) <= payloadLimit, '发布请求超过大小限制');
        phase = 'RELEASE_TRANSFER_FAILED';
        const response = await post(publishPath, token, body, transport);
        if (response.status === 409) phase = 'PUBLISH_CONFLICT_OR_PAUSED';
        assert(response.bytes && readDocument(response.bytes).data?.revision === issued.revision, '官方服务未确认预期修订');
        snapshot.distribution = 'PUBLISHED';
        phase = 'PUBLIC_DOWNLOAD_CHECK_FAILED';
        snapshot.downloadCheck = 'FAILED';
        try {
            snapshot.downloadedReleaseIds = await verifyPublicDownload(out, catalog, seal, transport);
            snapshot.downloadCheck = 'PASSED';
        } catch {
            // 即使公开下载失败，也向服务端回报本次真实结论。
        }
        const reportReason = await reportDownloadCheck(issued.revision, snapshot.downloadCheck === 'PASSED' ? 'passed' : 'failed',
            token, transport);
        snapshot.downloadCheckReport = reportReason ? 'FAILED' : 'ACKNOWLEDGED';
        if (reportReason) snapshot.downloadCheckReportReason = reportReason;
        assert(snapshot.downloadCheck === 'PASSED', '公开下载检查失败');
        if (reportReason) {
            phase = reportReason;
            throw new Error(phase);
        }
        return snapshot;
    } catch {
        snapshot.reason = phase;
        throw new Error(phase);
    } finally {
        writeStage(out, 'distribution.json', `${JSON.stringify(snapshot)}\n`);
    }
}

function configuredKey(env) {
    const key = crypto.createPrivateKey(env.DAWN_UPSTREAM_SIGNING_KEY);
    const expected = env.DAWN_UPSTREAM_VERIFY_PUBLIC_KEY ?? '';
    const mayUsePem = expected.startsWith('-----BEGIN PUBLIC KEY-----');
    const publicKey = mayUsePem ? crypto.createPublicKey(expected) : crypto.createPublicKey({
        key: Buffer.from(expected, 'base64'), type: 'spki', format: 'der',
    });
    assert(crypto.createPublicKey(key).equals(publicKey), '签发密钥不对应授权的客户端公钥');
    return key;
}

if (require.main === module) {
    const [candidateRoot, out, extra] = process.argv.slice(2);
    Promise.resolve().then(() => {
        assert(candidateRoot && out && !extra, '用法为 distribute.cjs <候选目录> <新暂存目录>');
        return distribute({ candidateRoot, out, key: configuredKey(process.env), token: process.env.DAWN_UPSTREAM_PUBLISH_TOKEN });
    }).then(snapshot => {
        console.log(`已下载核对 V3 修订 ${snapshot.revision}`);
    }).catch(error => {
        console.error(/^[A-Z_]+$/.test(error.message) ? error.message : '同步交接未完成，请核对签发配置和发布环境。');
        process.exitCode = 1;
    });
}

module.exports = { distribute };
