/**
 * 文件说明：多源发布与公开直链验活脚本的纯 Node.js 回归测试。
 */
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {
  buildCanonicalApkName,
  buildReleaseManifest,
  detectApkAbi,
  ensureMirrorTag,
  fetchOfficialRelease,
  hashFileSha256,
  officialReleaseText,
  parseCliArgs,
  prepareReleaseArtifacts,
  requireReleaseTag,
  syncLegacyManifest,
  uploadToCnb,
  uploadToGitCode,
  verifyAllOfficialAssets,
  verifyOfficialReleaseArtifacts,
  verifyPublicApkUrl
} from "./publish-mirrors.mjs";

test("ABI 检测与无空格规范文件名生成", () => {
  assert.equal(detectApkAbi("app-arm64-v8a-release.apk"), "arm64-v8a");
  assert.equal(detectApkAbi("app-armeabi-v7a-release.apk"), "armeabi-v7a");
  assert.equal(detectApkAbi("app-universal-release.apk"), "universal");
  assert.equal(detectApkAbi("app-release.apk"), "universal");
  assert.equal(buildCanonicalApkName("v2.0.0.00", "arm64-v8a"), "DawnCourse-v2.0.0.00-arm64-v8a.apk");
  assert.equal(buildCanonicalApkName("v2.0.0.00", "universal"), "DawnCourse-v2.0.0.00-universal.apk");
});

test("扫描并规范化三包产物并生成 checksums.sha256", () => {
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-prep-"));
  try {
    const inDir = path.join(tempRoot, "in");
    const outDir = path.join(tempRoot, "out");
    fs.mkdirSync(inDir);
    fs.writeFileSync(path.join(inDir, "app-universal-release.apk"), Buffer.concat([Buffer.from([0x50, 0x4b, 0x03, 0x04]), Buffer.from("uni")]));
    fs.writeFileSync(path.join(inDir, "app-arm64-v8a-release.apk"), Buffer.concat([Buffer.from([0x50, 0x4b, 0x03, 0x04]), Buffer.from("arm64")]));

    const artifacts = prepareReleaseArtifacts(inDir, outDir, "v2.0.0.00");
    assert.equal(artifacts.length, 2);
    assert.ok(fs.existsSync(path.join(outDir, "DawnCourse-v2.0.0.00-universal.apk")));
    assert.ok(fs.existsSync(path.join(outDir, "DawnCourse-v2.0.0.00-arm64-v8a.apk")));
    const checksums = fs.readFileSync(path.join(outDir, "checksums.sha256"), "utf8");
    assert.match(checksums, /DawnCourse-v2\.0\.0\.00-arm64-v8a\.apk/);
  } finally {
    fs.rmSync(tempRoot, { recursive: true, force: true });
  }
});

test("公开直链验活门禁：拦截 HTML 登录页，放行真实 ZIP 且 SHA-256 匹配的 APK", async () => {
  const validApk = Buffer.concat([Buffer.from([0x50, 0x4b, 0x03, 0x04]), Buffer.from("real-apk-binary")]);
  const crypto = await import("node:crypto");
  const expectedSha = crypto.createHash("sha256").update(validApk).digest("hex");

  const server = http.createServer((req, res) => {
    if (req.url === "/login-wall.apk") {
      res.writeHead(200, { "Content-Type": "text/html" });
      res.end("<html><body>请先登录 Gitee</body></html>");
      return;
    }
    if (req.url === "/valid.apk") {
      res.writeHead(200, { "Content-Type": "application/vnd.android.package-archive" });
      res.end(validApk);
      return;
    }
    if (req.url === "/partial.apk") {
      res.writeHead(206, { "Content-Type": "application/vnd.android.package-archive" });
      res.end(validApk.subarray(0, 6));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  try {
    const blocked = await verifyPublicApkUrl(`http://127.0.0.1:${port}/login-wall.apk`, expectedSha);
    assert.equal(blocked.ok, false);
    assert.match(blocked.reason, /ZIP\/APK/);

    const passed = await verifyPublicApkUrl(`http://127.0.0.1:${port}/valid.apk`, expectedSha);
    assert.equal(passed.ok, true);
    assert.equal(passed.bytes, validApk.length);

    const partial = await verifyPublicApkUrl(`http://127.0.0.1:${port}/partial.apk`, expectedSha);
    assert.equal(partial.ok, false);
    assert.match(partial.reason, /SHA-256 不匹配/);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test("构建的 version.json 严格兼容 1.0.6.x 老客户端契约且包含多源与 ABI 分包", () => {
  const verified = new Map([
    [
      "universal",
      [
        { label: "CNB 国内高速", url: "https://cnb.cool/a/b/-/releases/download/v2/u.apk", provider: "cnb", priority: 10 },
        { label: "GitCode 国内备用", url: "https://gitcode.com/a/b/releases/download/v2/u.apk", provider: "gitcode", priority: 20 }
      ]
    ],
    [
      "arm64-v8a",
      [
        { label: "CNB 国内高速", url: "https://cnb.cool/a/b/-/releases/download/v2/a64.apk", provider: "cnb", priority: 10 }
      ]
    ]
  ]);
  const manifest = buildReleaseManifest({
    versionCode: 141,
    versionName: "v2.0.0.00",
    channel: "stable",
    updateType: "patch", // 非兼容枚举应自动回退为 standard，防止老客户端崩溃
    title: "2.0 发布",
    updateContent: "多源升级",
    releaseDate: "2026-12-14",
    forceUpdate: false,
    minSupportedVersionCode: 135,
    downloadPageUrl: "https://yyh163.xyz/download",
    artifacts: [
      { abi: "universal", fileName: "u.apk", sha256: "a".repeat(64), fileSize: 17000000 },
      { abi: "arm64-v8a", fileName: "a64.apk", sha256: "b".repeat(64), fileSize: 11000000 }
    ],
    verifiedMirrorsByAbi: verified
  });

  assert.equal(manifest.type, "standard");
  assert.equal(manifest.downloadUrl, "https://cnb.cool/a/b/-/releases/download/v2/u.apk");
  assert.equal(manifest.mirrors.length, 2);
  assert.equal(manifest.abiPackages["arm64-v8a"].fileSize, 11000000);
});

/** 创建官方资产摘要测试夹具，文件内容仅用于验证分发契约。 */
function writeReleaseFixture(directory, fileName, contents) {
  const filePath = path.join(directory, fileName);
  fs.writeFileSync(filePath, contents);
  const { sha256, fileSize } = hashFileSha256(filePath);
  return {
    item: { fileName, filePath, sha256, fileSize },
    asset: { name: fileName, state: "uploaded", size: fileSize, digest: `sha256:${sha256}` }
  };
}

test("历史单包凭官方摘要按原名回填，缺失摘要或长度不符时拒绝", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-legacy-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const { asset, item } = writeReleaseFixture(dir, "Dawn.Course.apk", "旧版 APK 测试数据");
  const tag = "v1.0.6.1";
  const release = { tag_name: tag, draft: false, published_at: "2026-09-04T00:00:00Z", assets: [asset] };

  assert.deepEqual(verifyOfficialReleaseArtifacts(release, dir, tag), {
    legacy: true, artifacts: [{ ...item, abi: "universal" }]
  });
  assert.deepEqual(fs.readdirSync(dir), ["Dawn.Course.apk"]);
  assert.throws(() => verifyOfficialReleaseArtifacts({ ...release, draft: true }, dir, tag), /已发布 Release/);
  assert.throws(() => verifyOfficialReleaseArtifacts(release, dir, "v1.0.6.2"), /目标 Tag/);
  const digest = asset.digest;
  delete asset.digest;
  assert.throws(() => verifyOfficialReleaseArtifacts(release, dir, tag), /有效 SHA-256/);
  asset.digest = digest;
  asset.size += 1;
  assert.throws(() => verifyOfficialReleaseArtifacts(release, dir, tag), /长度或 SHA-256/);
});

test("规范 Release 同时要求官方资产摘要与三包 checksums.sha256 一致", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-official-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const tag = "v2.0.0.00";
  const abis = ["universal", "arm64-v8a", "armeabi-v7a"];
  const apks = abis.map((abi) => writeReleaseFixture(dir, buildCanonicalApkName(tag, abi), abi));
  const entries = apks.map(({ item }) => `${item.sha256}  ${item.fileName}`);
  const { asset } = writeReleaseFixture(dir, "checksums.sha256", entries.join("\n") + "\n");
  const release = { tag_name: tag, draft: false, published_at: "2026-12-14T00:00:00Z", assets: [asset, ...apks.map((apk) => apk.asset)] };
  const actual = verifyOfficialReleaseArtifacts(release, dir, tag);
  assert.equal(actual.legacy, false);
  assert.deepEqual(actual.artifacts.map(({ abi }) => abi), abis);

  fs.writeFileSync(apks[0].item.filePath, "universam");
  assert.throws(() => verifyOfficialReleaseArtifacts(release, dir, tag), /SHA-256 不一致/);
  fs.writeFileSync(apks[0].item.filePath, abis[0]);

  release.assets[0] = writeReleaseFixture(dir, "checksums.sha256", entries.slice(1).join("\n")).asset;
  assert.throws(() => verifyOfficialReleaseArtifacts(release, dir, tag), /列表或 checksums.sha256/);
});

test("所有附件按原名和摘要验证，允许空附件并拒绝重复或路径名称", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-assets-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const tag = "release/notes-1";
  const fixtures = [
    writeReleaseFixture(dir, "说明.md", "正文"),
    writeReleaseFixture(dir, "archive.custom", Buffer.from([0, 1, 2])),
    writeReleaseFixture(dir, "empty.txt", "")
  ];
  const release = { tag_name: tag, draft: false, published_at: "now", name: null, body: null, assets: fixtures.map((x) => x.asset) };
  assert.deepEqual(verifyAllOfficialAssets(release, dir, tag), fixtures.map((x) => x.item));
  assert.deepEqual(verifyAllOfficialAssets({ ...release, assets: [] }, dir, tag), []);
  assert.throws(() => verifyAllOfficialAssets({ ...release, assets: [fixtures[0].asset, fixtures[0].asset] }, dir, tag), /重复/);
  assert.throws(() => verifyAllOfficialAssets({ ...release, assets: [{ ...fixtures[0].asset, name: "../escape" }] }, dir, tag), /文件名无效/);
  assert.throws(() => verifyAllOfficialAssets({ ...release, assets: [{ ...fixtures[0].asset, digest: null }] }, dir, tag), /有效 SHA-256/);
  assert.deepEqual(officialReleaseText(release, tag), { title: tag, body: "" });
  assert.deepEqual(officialReleaseText({ name: "", body: "原文\r\n" }, tag), { title: "", body: "原文\r\n" });
});

test("GitHub 按 Release ID 完整分页并按资产 ID 下载任意后缀", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-fetch-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const oldRepo = process.env.GITHUB_REPOSITORY;
  process.env.GITHUB_REPOSITORY = "HF-CYGG/Dawn-Course";
  t.after(() => { if (oldRepo === undefined) delete process.env.GITHUB_REPOSITORY; else process.env.GITHUB_REPOSITORY = oldRepo; });
  const crypto = await import("node:crypto");
  const contents = Buffer.from("原始附件");
  const digest = `sha256:${crypto.createHash("sha256").update(contents).digest("hex")}`;
  const assets = Array.from({ length: 101 }, (_, i) => ({ id: i + 1, name: `file-${i}.custom`, state: "uploaded", size: contents.length, digest }));
  const release = { id: 19, tag_name: "release/1", draft: false, published_at: "now", name: null, body: null, prerelease: false };
  const base = "https://api.github.com/repos/HF-CYGG/Dawn-Course";
  const requests = [];
  t.mock.method(globalThis, "fetch", async (input, options) => {
    const url = String(input);
    requests.push(url);
    assert.equal(options.headers.Authorization, "Bearer fixture");
    if (url === `${base}/releases/tags/release%2F1`) return Response.json(release);
    if (url === `${base}/releases/19/assets?per_page=100&page=1`) {
      return Response.json(assets.slice(0, 99), { headers: { link: '<https://api.github.com/repositories/123/releases/19/assets?per_page=100&page=2>; rel="next"' } });
    }
    if (url === `${base}/releases/19/assets?per_page=100&page=2`) return Response.json(assets.slice(99));
    assert.match(url, /\/releases\/assets\/\d+$/);
    assert.equal(options.headers.Accept, "application/octet-stream");
    return new Response(contents);
  });
  const releaseJsonPath = path.join(dir, "release.json");
  const inputDir = path.join(dir, "files");
  await fetchOfficialRelease({ tag: release.tag_name, inputDir, releaseJsonPath, token: "fixture" });
  assert.equal(JSON.parse(fs.readFileSync(releaseJsonPath, "utf8")).assets.length, 101);
  assert.equal(JSON.parse(fs.readFileSync(releaseJsonPath, "utf8")).name, null);
  assert.equal(fs.readdirSync(inputDir).length, 101);
  assert.equal(requests.filter((url) => url.endsWith("page=2")).length, 2);
  assert.equal(requests.filter((url) => /\/releases\/assets\/\d+$/.test(url)).length, 101);
});

test("以选项形式安全传递破折号开头标签并兼容原有参数格式", () => {
  assert.equal(parseCliArgs(["--tag=--notes"])["tag"], "--notes");
  assert.equal(parseCliArgs(["--tag", "v1.2.3"])["tag"], "v1.2.3");
  assert.doesNotThrow(() => requireReleaseTag("--notes"));
});

test("仅稳定自动入口按 GitHub 最新 Release ID 决定镜像 latest", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-latest-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const oldRepo = process.env.GITHUB_REPOSITORY;
  process.env.GITHUB_REPOSITORY = "HF-CYGG/Dawn-Course";
  t.after(() => { if (oldRepo === undefined) delete process.env.GITHUB_REPOSITORY; else process.env.GITHUB_REPOSITORY = oldRepo; });
  const base = "https://api.github.com/repos/HF-CYGG/Dawn-Course";
  const release = { id: 42, tag_name: "v1.0", draft: false, published_at: "now", name: "标题", body: null, prerelease: false };
  let latestReply = () => Response.json({ id: 42, draft: false, prerelease: false });
  let latestCalls = 0;
  t.mock.method(globalThis, "fetch", async (input) => {
    const url = String(input);
    if (url === `${base}/releases/tags/v1.0`) return Response.json(release);
    if (url === `${base}/releases/42/assets?per_page=100&page=1`) return Response.json([]);
    if (url === `${base}/releases/latest`) { latestCalls += 1; return latestReply(); }
    throw new Error("意外请求");
  });
  let serial = 0;
  const run = async (autoLatest) => {
    const output = path.join(dir, `result-${serial++}.json`);
    await fetchOfficialRelease({ tag: release.tag_name, inputDir: path.join(dir, `files-${serial}`), releaseJsonPath: output, token: "fixture", autoLatest });
    return JSON.parse(fs.readFileSync(output, "utf8")).mirror_update_latest;
  };
  assert.equal(await run(true), true);
  latestReply = () => Response.json({ id: 43, draft: false, prerelease: false });
  assert.equal(await run(true), false);
  latestReply = () => new Response(null, { status: 404 });
  assert.equal(await run(true), false);
  latestReply = () => new Response(null, { status: 500 });
  await assert.rejects(run(true), /HTTP 500/);
  assert.equal(await run(false), false);
  release.prerelease = true;
  assert.equal(await run(true), false);
  assert.equal(latestCalls, 4);
});

test("CNB 同名附件字节冲突时不上传，已验证的其他附件仍保留", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-conflict-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const good = writeReleaseFixture(dir, "readme.md", "正确内容").item;
  const bad = writeReleaseFixture(dir, "data.bin", "目标内容").item;
  const api = "https://api.cnb.cool/local/example/-";
  const tag = "v1.0";
  const commit = "a".repeat(40);
  const release = { tag_name: tag, id: "one", name: "标题", body: "", assets: [{ name: good.fileName }, { name: bad.fileName }] };
  let uploads = 0;
  t.mock.method(globalThis, "fetch", async (input) => {
    const url = String(input);
    if (url === `${api}/git/tags/${tag}`) return Response.json({ name: tag, commit: { sha: commit } });
    if (url === `${api}/releases/tags/${tag}`) return Response.json(release);
    if (url.includes("asset-upload-url")) { uploads += 1; return new Response(null, { status: 500 }); }
    if (url.endsWith("/readme.md")) return new Response("正确内容");
    if (url.endsWith("/data.bin")) return new Response("历史内容");
    throw new Error("意外请求");
  });
  const links = await uploadToCnb({ repo: "local/example", token: "fixture", tag, commit, title: "标题", body: "", artifacts: [good, bad] });
  assert.equal(links.size, 1);
  assert.ok(links.has(good.fileName));
  assert.equal(uploads, 0);
});

test("CNB 完成同源确认后验活公开附件，外站确认地址不会收到令牌", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-cnb-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const bytes = Buffer.from([0x50, 0x4b, 0x03, 0x04, 0xab]);
  const { item } = writeReleaseFixture(dir, "Dawn.Course.apk", bytes);
  const tag = "v1.0.6.1";
  const commit = "a".repeat(40);
  const api = "https://api.cnb.cool/local/example/-";
  const release = `${api}/releases/one`;
  const downloadUrl = `https://cnb.cool/local/example/-/releases/download/${tag}/${item.fileName}`;
  const uploadUrl = "https://storage.example.invalid/asset?signature=fixture";
  const confirmationUrl = `${release}/asset-upload-confirmation/fixture/apk`;
  let hasRelease = false;
  let releaseBody = "第一行\r\n第二行";
  let confirmation = confirmationUrl;
  const writes = [];
  t.mock.method(globalThis, "fetch", async (input, options) => {
    const url = String(input);
    if (url === `${api}/git/tags/${tag}`) return Response.json({ name: tag, commit: { sha: commit } });
    if (url === `${api}/releases/tags/${tag}`) {
      return hasRelease ? Response.json({ tag_name: tag, id: "one", name: "发布标题", body: releaseBody, assets: [] }) : new Response(null, { status: 404 });
    }
    if (url === `${api}/releases`) {
      assert.equal(options.method, "POST");
      const payload = JSON.parse(options.body);
      assert.equal(payload.target_commitish, commit);
      assert.equal(payload.make_latest, "false");
      assert.equal(payload.name, "发布标题");
      assert.equal(payload.body, "第一行\n第二行");
      hasRelease = true;
      return Response.json({ tag_name: tag, id: "one", assets: [] }, { status: 201 });
    }
    if (url === `${release}/asset-upload-url`) {
      assert.equal(options.method, "POST");
      assert.deepEqual(JSON.parse(options.body), { asset_name: item.fileName, size: bytes.length, overwrite: false });
      return Response.json({ upload_url: uploadUrl, verify_url: confirmation }, { status: 201 });
    }
    if (url === uploadUrl) {
      writes.push("put");
      assert.equal(options.method, "PUT");
      assert.equal(options.redirect, "error");
      assert.equal(new Headers(options.headers).has("authorization"), false);
      const chunks = [];
      for await (const chunk of options.body) chunks.push(chunk);
      assert.deepEqual(Buffer.concat(chunks), bytes);
      return new Response(null, { status: 200 });
    }
    if (url === confirmationUrl) {
      writes.push("confirm");
      assert.equal(options.method, "POST");
      assert.equal(options.redirect, "error");
      assert.equal(options.headers.Authorization, "Bearer fixture");
      return new Response(null, { status: 200 });
    }
    assert.equal(url, downloadUrl);
    assert.equal(new Headers(options.headers).has("authorization"), false);
    return writes.includes("confirm") ? new Response(bytes) : new Response(null, { status: 403 });
  });

  const params = { repo: "local/example", token: "fixture", tag, commit, title: "发布标题", body: "第一行\n第二行", artifacts: [{ ...item, abi: "universal" }] };
  assert.deepEqual(await uploadToCnb(params), new Map([[item.fileName, downloadUrl]]));
  assert.deepEqual(writes, ["put", "confirm"]);

  writes.length = 0;
  confirmation = "https://wrong.example.invalid/api/confirm";
  assert.deepEqual(await uploadToCnb(params), new Map());
  assert.deepEqual(writes, []);

  releaseBody = "不同的说明";
  await assert.rejects(uploadToCnb(params), { message: "CNB Release 标题或说明与 GitHub 不一致" });
  assert.deepEqual(writes, []);
});

test("GitCode 先校验 Tag，使用官方上传下载接口并复用已验活同名附件", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-gitcode-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const bytes = Buffer.from([0x50, 0x4b, 0x03, 0x04, 0xac]);
  const tag = "v2.0.0.00-beta.1";
  const commit = "b".repeat(40);
  const { item } = writeReleaseFixture(dir, buildCanonicalApkName(tag, "universal"), bytes);
  const api = "https://api.gitcode.com/api/v5/repos/local/example";
  const uploadUrl = "https://storage.example.invalid/asset?signature=fixture";
  const downloadUrl = `${api}/releases/${tag}/attach_files/${item.fileName}/download`;
  let mirrorCommit = "c".repeat(40);
  let hasRelease = false;
  let releaseTitle = tag;
  let releaseBody = "候选\r\n说明";
  let uploads = 0;
  let creates = 0;
  t.mock.method(globalThis, "fetch", async (input, options) => {
    const url = String(input);
    if (url === `${api}/tags?page=1&per_page=100`) {
      return Response.json([{ name: tag, commit: { sha: mirrorCommit } }]);
    }
    if (url === `${api}/releases/tags/${tag}`) {
      return hasRelease
        ? Response.json({ tag_name: tag, name: releaseTitle, body: releaseBody, assets: uploads ? [{ name: item.fileName }] : [] })
        : new Response(null, { status: 404 });
    }
    if (url === `${api}/releases`) {
      creates += 1;
      assert.equal(options.method, "POST");
      assert.equal(options.headers.Authorization, "Bearer fixture");
      assert.equal(JSON.parse(options.body).release_status, "pre");
      assert.equal(JSON.parse(options.body).target_commitish, commit);
      assert.equal(JSON.parse(options.body).name, tag);
      assert.equal(JSON.parse(options.body).body, "候选\n说明");
      hasRelease = true;
      return Response.json({ tag_name: tag, assets: [] });
    }
    if (url === `${api}/releases/${tag}/upload_url?file_name=${item.fileName}`) {
      assert.equal(options.headers.Authorization, "Bearer fixture");
      return Response.json({ url: uploadUrl, headers: {
        "Content-Type": "application/octet-stream",
        "x-obs-meta-project-id": "fixture",
        "x-obs-acl": "public-read",
        "x-obs-callback": "fixture",
        Authorization: "unexpected"
      } });
    }
    if (url === uploadUrl) {
      const headers = new Headers(options.headers);
      assert.equal(options.method, "PUT");
      assert.equal(headers.get("x-obs-callback"), "fixture");
      assert.equal(headers.has("authorization"), false);
      const chunks = [];
      for await (const chunk of options.body) chunks.push(chunk);
      assert.deepEqual(Buffer.concat(chunks), bytes);
      uploads += 1;
      return new Response(null, { status: 200 });
    }
    assert.equal(url, downloadUrl);
    assert.equal(new Headers(options.headers).has("authorization"), false);
    return uploads ? new Response(bytes) : new Response(null, { status: 403 });
  });

  const params = {
    repo: "local/example", token: "fixture", tag, commit, title: tag, body: "候选\n说明", prerelease: true,
    artifacts: [{ ...item, abi: "universal" }]
  };
  await assert.rejects(uploadToGitCode(params), /未指向 GitHub 正式发布提交/);
  assert.equal(creates, 0);
  mirrorCommit = commit;
  assert.deepEqual(await uploadToGitCode(params), new Map([[item.fileName, downloadUrl]]));
  assert.deepEqual(await uploadToGitCode(params), new Map([[item.fileName, downloadUrl]]));
  assert.equal(creates, 1);
  assert.equal(uploads, 1);
  releaseBody = "不同的说明";
  await assert.rejects(uploadToGitCode(params), { message: "GitCode Release 标题或说明与 GitHub 不一致" });
  releaseBody = "候选\n说明";
  releaseTitle = "不同的标题";
  await assert.rejects(uploadToGitCode(params), { message: "GitCode Release 标题或说明与 GitHub 不一致" });
  assert.equal(creates, 1);
  assert.equal(uploads, 1);
});

test("补同步作业仅使用已发布 Release 的原始 APK", () => {
  const mirrorWorkflow = fs.readFileSync(new URL("../../.github/workflows/android-release-mirrors.yml", import.meta.url), "utf8");
  assert.match(mirrorWorkflow, /release:\s+types: \[published\]/);
  assert.match(mirrorWorkflow, /workflow_dispatch:\s+inputs:\s+tag:/);
  assert.match(mirrorWorkflow, /--fetch-release-json "\$release_json"/);
  assert.match(mirrorWorkflow, /select\(\.tag_name == \$tag and \.draft == false and \.published_at != null\)/);
  assert.doesNotMatch(mirrorWorkflow, /gh release download|--pattern/);
  assert.doesNotMatch(mirrorWorkflow, /actions\/download-artifact/);
  assert.match(mirrorWorkflow, /github\.ref == 'refs\/heads\/main' && github\.ref_protected/);
  assert.match(mirrorWorkflow, /\(github\.event\.repository\.default_branch == 'main' \|\| github\.event_name == 'schedule'\)/);
  assert.match(mirrorWorkflow, /github\.event_name == 'schedule' && github\.ref == 'refs\/heads\/main' && github\.ref_protected && inputs\.tag != ''/);
  assert.match(mirrorWorkflow, /github\.workflow_ref == 'HF-CYGG\/Dawn-Course\/\.github\/workflows\/android-release-reconcile\.yml@refs\/heads\/main'/);
  assert.equal((mirrorWorkflow.match(/--tag="\$TAG"/g) ?? []).length, 2);
  assert.match(mirrorWorkflow, /group: android-release-mirrors-\$\{\{ inputs\.tag \|\| github\.event\.release\.tag_name \}\}\s+cancel-in-progress: false\s+queue: max/);
  assert.match(mirrorWorkflow, /AUTO_LATEST: \$\{\{ \(github\.event_name == 'release' \|\| github\.event_name == 'schedule'\)/);
  assert.match(mirrorWorkflow, /--auto-latest="\$AUTO_LATEST"/);
  const mirrorScript = fs.readFileSync(new URL("./publish-mirrors.mjs", import.meta.url), "utf8");
  assert.match(mirrorScript, /updateLatest: writeLegacy \|\| release\.mirror_update_latest === true/);
  assert.match(mirrorWorkflow, /if \[\[ ! "\$commit" =~ \^\[a-f0-9\]\{40\}\$ \]\]/);
  assert.match(mirrorWorkflow, /TRUSTED_COMMIT: \$\{\{ steps\.trusted\.outputs\.commit \}\}/);
  assert.match(mirrorWorkflow, /gh api -H 'Accept: application\/vnd\.github\.raw\+json' \\\s+"repos\/HF-CYGG\/Dawn-Course\/contents\/scripts\/release\/publish-mirrors\.mjs\?ref=\$TRUSTED_COMMIT" \\\s+> scripts\/release\/publish-mirrors\.mjs/);
  assert.doesNotMatch(mirrorWorkflow, /actions\/checkout@/);
  assert.match(mirrorWorkflow, /BUILD_COMMIT: \$\{\{ github\.event_name == 'release' && github\.sha \|\| inputs\.commit \}\}/);
  assert.match(mirrorWorkflow, /git init --bare --template= --object-format=sha1/);
  assert.match(mirrorWorkflow, /refs\/tags\/\$TAG:refs\/dawn-release\/source/);
  assert.doesNotMatch(mirrorWorkflow, /gradlew|assembleRelease|git fetch --depth/);
  assert.match(mirrorWorkflow, /if: .*inputs\.sync_legacy == true/);
  assert.match(mirrorWorkflow, /steps\.backend\.outcome == 'success' && steps\.backend\.outputs\.allow_fallback == 'true'/);
  assert.match(mirrorWorkflow, /steps\.mirror\.outputs\.mirrors_incomplete == 'true'/);
  assert.doesNotMatch(mirrorWorkflow, /^\s*if:.*secrets\./m);
});

test("镜像空仓只接收原始 Tag，附注 Tag 按提交校验，重跑不再推送", () => {
  const commit = "a".repeat(40);
  const tagObject = "b".repeat(40);
  const tag = "v1.0.6.1";
  const repo = "local/project";
  const endpoint = `https://gitcode.com/${repo}.git`;
  const token = "fixture-private-token";
  const tagRef = `refs/tags/${tag}`;
  const options = { provider: "gitcode", repo, token, gitUsername: "publisher", tag, commit, sourceDir: "official.git" };
  const calls = [];
  let uploaded = false;
  const execute = (file, args, { env, cwd }) => {
    assert.equal(file, "git");
    assert.equal(cwd, options.sourceDir);
    if (args[0] === "rev-parse") {
      assert.equal(env.GIT_CONFIG_COUNT, undefined);
      return { status: 0, stdout: args[1] === "--is-shallow-repository" ? "false\n" : `${commit}\n` };
    }
    assert.equal(env.GIT_CONFIG_KEY_0, `http.${endpoint}.extraHeader`);
    assert.equal(env.GIT_CONFIG_KEY_1, "http.followRedirects");
    assert.equal(env.GIT_CONFIG_VALUE_1, "false");
    assert.equal(env.GIT_ALLOW_PROTOCOL, "https");
    const encoded = Buffer.from(`publisher:${token}`).toString("base64");
    assert.equal(env.GIT_CONFIG_VALUE_0, `Authorization: Basic ${encoded}`);
    assert.ok(!args.some((arg) => arg.includes(token) || arg.includes(encoded)));
    calls.push(args);
    if (args[0] === "ls-remote") {
      return { status: 0, stdout: uploaded ? `${tagObject}\t${tagRef}\n${commit}\t${tagRef}^{}\n` : "" };
    }
    uploaded = true;
    return { status: 0, stdout: "" };
  };
  ensureMirrorTag(options, execute);
  ensureMirrorTag(options, execute);
  const lookup = ["ls-remote", "--", endpoint, tagRef, `${tagRef}^{}`];
  assert.deepEqual(calls, [
    lookup,
    ["push", "--no-follow-tags", "--recurse-submodules=no", "--", endpoint, `refs/dawn-release/source:${tagRef}`],
    lookup,
    lookup
  ]);
});

test("镜像 Tag 冲突、浅仓和畸形路径均拒绝推送，Git 错误只输出固定诊断", () => {
  const commit = "a".repeat(40);
  const tag = "v1.0.6.1";
  const token = "fixture-private-token";
  const options = { provider: "cnb", repo: "group/nested/project", token, tag, commit, sourceDir: "official.git" };
  let shallow = false;
  let remote = `${"b".repeat(40)}\trefs/tags/${tag}\n`;
  const writes = [];
  const execute = (_file, args, { env }) => {
    if (args[0] === "rev-parse") {
      return { status: 0, stdout: args[1] === "--is-shallow-repository" ? String(shallow) : commit };
    }
    assert.equal(env.GIT_CONFIG_VALUE_0, `Authorization: Basic ${Buffer.from(`cnb:${token}`).toString("base64")}`);
    assert.equal(env.GIT_CONFIG_KEY_0, "http.https://cnb.cool/group/nested/project.git.extraHeader");
    if (args[0] === "ls-remote") return { status: 0, stdout: remote };
    writes.push(args);
    return { status: 128, stdout: token, stderr: token };
  };
  assert.throws(() => ensureMirrorTag(options, execute), /同名 Tag 指向其他提交/);
  shallow = true;
  assert.throws(() => ensureMirrorTag(options, execute), /浅仓/);
  assert.throws(() => ensureMirrorTag({ ...options, repo: "group/project?host=other" }, execute), /仓库标识/);
  assert.deepEqual(writes, []);

  shallow = false;
  remote = "";
  assert.throws(() => ensureMirrorTag(options, execute), { message: "镜像 Git 拒绝写入此 Tag，请核对令牌、标签保护和空仓策略" });
  assert.equal(writes.length, 1);
});

test("只有全量激活成功或后端未配置时允许 stable 静态兜底", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dawn-rel-backend-"));
  const file = path.join(dir, "version.json");
  const urlName = "APP_RELEASE_SYNC_URL";
  const tokenName = "APP_RELEASE_SYNC_TOKEN";
  const original = { [urlName]: process.env[urlName], [tokenName]: process.env[tokenName] };
  t.after(() => {
    fs.rmSync(dir, { recursive: true, force: true });
    for (const [name, value] of Object.entries(original)) {
      if (value === undefined) delete process.env[name];
      else process.env[name] = value;
    }
  });
  fs.writeFileSync(file, JSON.stringify({ versionCode: 142, versionName: "v2.0.0.00", channel: "stable" }));
  delete process.env[urlName];
  delete process.env[tokenName];
  assert.equal(await syncLegacyManifest(file, {}), true);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "true", "rollout-percent": "100" }), true);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "false", "rollout-percent": "100" }), false);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "true", "rollout-percent": "20" }), false);
  process.env[urlName] = "https://backend.example.invalid/api/v1/ci/app-releases/sync";
  await assert.rejects(syncLegacyManifest(file, {}), /配置不完整/);
  process.env[tokenName] = "fixture";

  let reply = () => new Response("fixture", { status: 502 });
  t.mock.method(globalThis, "fetch", async () => reply());
  await assert.rejects(syncLegacyManifest(file, {}), /HTTP 502/);
  const backendReply = (status, rolloutPercent) => () => Response.json({
    code: 0, data: { release: { versionCode: 142, channel: "stable", status, rolloutPercent } }
  });
  reply = backendReply("draft", 100);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "false" }), false);
  reply = backendReply("canary", 20);
  assert.equal(await syncLegacyManifest(file, { "rollout-percent": "20" }), false);
  reply = backendReply("active", 100);
  assert.equal(await syncLegacyManifest(file, {}), true);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "true", "rollout-percent": "100" }), true);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "false", "rollout-percent": "100" }), false);
  assert.equal(await syncLegacyManifest(file, { "auto-activate": "true", "rollout-percent": "20" }), false);
});
