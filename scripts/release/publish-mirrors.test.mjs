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
  prepareReleaseArtifacts,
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
