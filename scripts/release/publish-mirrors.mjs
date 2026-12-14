#!/usr/bin/env node
/**
 * 文件说明：Dawn Course 方案 A（CNB + GitCode + GitHub）多源自动分发、匿名直链验活与元数据同步脚本。
 *
 * 零第三方依赖（仅使用 Node.js 20+ 内置 API），由 GitHub Actions `android-release.yml` 调用，也可本地演练。
 * 核心职责：
 * 1. 收集正式签名的 universal / arm64-v8a / armeabi-v7a APK，重命名为无空格规范文件名并计算 SHA-256 与字节大小；
 * 2. 并行/顺序推送附件至腾讯云 CNB（国内主源）与 GitCode（国内备源）；
 * 3. 对 CNB / GitCode / GitHub 全部候选公开直链执行真实匿名下载验活（校验 HTTP 200/206、ZIP 文件头与完整 SHA-256）；
 * 4. 输出 100% 兼容 1.0.6.x 老客户端的 version.json 清单，并可选自动推送至自建运维后端 `/api/v1/ci/app-releases/sync`。
 */

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const COMPATIBLE_UPDATE_TYPES = new Set(["standard", "bugfix", "security", "feature", "major"]);

/** 计算本地文件 SHA-256（小写 64 位十六进制）与文件大小。 */
export function hashFileSha256(filePath) {
  const hash = crypto.createHash("sha256");
  const buffer = fs.readFileSync(filePath);
  hash.update(buffer);
  return {
    sha256: hash.digest("hex").toLowerCase(),
    fileSize: buffer.length
  };
}

/** 识别 Gradle 分包产物对应的架构标签（universal / arm64-v8a / armeabi-v7a）。 */
export function detectApkAbi(fileName) {
  const lower = String(fileName || "").toLowerCase();
  if (lower.includes("arm64-v8a")) return "arm64-v8a";
  if (lower.includes("armeabi-v7a")) return "armeabi-v7a";
  if (lower.includes("x86_64")) return "x86_64";
  if (lower.includes("x86")) return "x86";
  return "universal";
}

/** 生成规范无空格的发布 APK 文件名（适配 Obtainium / IzzyOnDroid / CLI 下载器）。 */
export function buildCanonicalApkName(tag, abi) {
  const cleanTag = String(tag || "v0.0.0").trim().replace(/[^a-zA-Z0-9._-]/g, "");
  return `DawnCourse-${cleanTag}-${abi}.apk`;
}

/** 扫描输入目录中的 APK 并拷贝为规范文件名到输出目录。 */
export function prepareReleaseArtifacts(inputDir, outputDir, tag) {
  fs.mkdirSync(outputDir, { recursive: true });
  const files = fs
    .readdirSync(inputDir)
    .filter((name) => name.toLowerCase().endsWith(".apk"))
    .sort();

  const artifacts = [];
  const seenAbis = new Set();

  for (const name of files) {
    const srcPath = path.join(inputDir, name);
    if (!fs.statSync(srcPath).isFile()) continue;
    const abi = detectApkAbi(name);
    if (seenAbis.has(abi)) continue;
    seenAbis.add(abi);

    const canonicalName = buildCanonicalApkName(tag, abi);
    const destPath = path.join(outputDir, canonicalName);
    if (path.resolve(srcPath) !== path.resolve(destPath)) {
      fs.copyFileSync(srcPath, destPath);
    }
    const { sha256, fileSize } = hashFileSha256(destPath);
    artifacts.push({ abi, fileName: canonicalName, filePath: destPath, sha256, fileSize });
  }

  // 生成标准 checksums.sha256 伴随文件，供 Obtainium / 人工核验
  const checksumText = artifacts.map((item) => `${item.sha256}  ${item.fileName}`).join("\n") + "\n";
  fs.writeFileSync(path.join(outputDir, "checksums.sha256"), checksumText, "utf8");
  return artifacts;
}

/**
 * 匿名验活公开下载直链：
 * 1. 验证 HTTP 200；
 * 2. 验证前 4 字节为合法 ZIP/APK 头（识破 Gitee/代理登录拦截 HTML 页）；
 * 3. 流式计算完整响应 SHA-256，必须与本地签名产物 100% 一致。
 */
export async function verifyPublicApkUrl(url, expectedSha256, timeoutMs = 45000) {
  const startedAt = Date.now();
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch(url, {
      method: "GET",
      redirect: "follow",
      headers: { "User-Agent": "DawnCourse-ReleaseGate/2.0" },
      signal: controller.signal
    });
    if (!response.ok || !response.body) {
      return { ok: false, url, status: response.status, latencyMs: Date.now() - startedAt, reason: `HTTP ${response.status}` };
    }
    const hash = crypto.createHash("sha256");
    let header = Buffer.alloc(0);
    let totalBytes = 0;
    for await (const chunk of response.body) {
      const buf = Buffer.from(chunk);
      if (header.length < 4) {
        header = Buffer.concat([header, buf.subarray(0, 4 - header.length)]);
      }
      totalBytes += buf.length;
      hash.update(buf);
    }
    const zipOk =
      header.length >= 4 &&
      header[0] === 0x50 &&
      header[1] === 0x4b &&
      ((header[2] === 0x03 && header[3] === 0x04) ||
        (header[2] === 0x05 && header[3] === 0x06) ||
        (header[2] === 0x07 && header[3] === 0x08));
    if (!zipOk) {
      return {
        ok: false,
        url,
        status: response.status,
        latencyMs: Date.now() - startedAt,
        reason: "响应不是合法 ZIP/APK（疑似登录页或防盗链拦截）"
      };
    }
    const actualSha256 = hash.digest("hex").toLowerCase();
    if (actualSha256 !== expectedSha256.toLowerCase()) {
      return {
        ok: false,
        url,
        status: response.status,
        latencyMs: Date.now() - startedAt,
        reason: `SHA-256 不匹配（actual=${actualSha256.slice(0, 12)}）`
      };
    }
    return {
      ok: true,
      url,
      status: response.status,
      bytes: totalBytes,
      latencyMs: Date.now() - startedAt,
      reason: ""
    };
  } catch (error) {
    return {
      ok: false,
      url,
      status: 0,
      latencyMs: Date.now() - startedAt,
      reason: error instanceof Error ? error.message : String(error)
    };
  } finally {
    clearTimeout(timer);
  }
}

/** 推送 Release 与 APK 附件至腾讯云 CNB（cnb.cool）。 */
async function uploadToCnb({ repo, token, tag, title, body, prerelease, artifacts }) {
  const apiBase = (process.env.CNB_API_BASE || "https://api.cnb.cool").replace(/\/+$/, "");
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: "application/json",
    "Content-Type": "application/json"
  };

  // 1. 创建或获取目标 Tag 对应的 Release
  let releaseId = "";
  const createRes = await fetch(`${apiBase}/${repo}/-/releases`, {
    method: "POST",
    headers,
    body: JSON.stringify({
      tag_name: tag,
      name: title || `Release ${tag}`,
      body: body || "",
      prerelease: Boolean(prerelease),
      draft: false
    })
  });
  if (createRes.ok) {
    const created = await createRes.json();
    releaseId = String(created.id || created.release_id || "");
  } else {
    const lookupRes = await fetch(`${apiBase}/${repo}/-/releases/tags/${encodeURIComponent(tag)}`, {
      method: "GET",
      headers
    });
    if (!lookupRes.ok) {
      throw new Error(`CNB 创建/查询 Release 失败：HTTP ${createRes.status} / ${lookupRes.status}`);
    }
    const existing = await lookupRes.json();
    releaseId = String(existing.id || existing.release_id || "");
  }
  if (!releaseId) {
    throw new Error("CNB Release 响应中未找到 release id");
  }

  // 2. 逐个申请预签名上传地址并直传 APK
  const uploadedUrls = new Map();
  for (const item of artifacts) {
    const initRes = await fetch(`${apiBase}/${repo}/-/releases/${encodeURIComponent(releaseId)}/asset-upload-url`, {
      method: "POST",
      headers,
      body: JSON.stringify({
        asset_name: item.fileName,
        size: item.fileSize,
        overwrite: true
      })
    });
    if (!initRes.ok) {
      throw new Error(`CNB 获取附件上传链接失败 (${item.fileName})：HTTP ${initRes.status}`);
    }
    const initData = await initRes.json();
    const uploadUrl = String(initData.upload_url || initData.url || "");
    const verifyUrl = String(initData.verify_url || "");
    if (!uploadUrl) {
      throw new Error(`CNB 返回空 upload_url (${item.fileName})`);
    }
    const fileBuf = fs.readFileSync(item.filePath);
    const putRes = await fetch(uploadUrl, {
      method: "PUT",
      headers: {
        "Content-Type": "application/vnd.android.package-archive",
        "Content-Length": String(fileBuf.length)
      },
      body: fileBuf
    });
    if (!putRes.ok) {
      throw new Error(`CNB 上传附件失败 (${item.fileName})：HTTP ${putRes.status}`);
    }
    if (verifyUrl) {
      const confirmRes = await fetch(verifyUrl, {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, Accept: "application/json" }
      });
      if (!confirmRes.ok) {
        throw new Error(`CNB 确认附件上传失败 (${item.fileName})：HTTP ${confirmRes.status}`);
      }
    }
    uploadedUrls.set(item.abi, `https://cnb.cool/${repo}/-/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(item.fileName)}`);
  }
  return uploadedUrls;
}

/** 推送 Release 与 APK 附件至 GitCode（gitcode.com）。 */
async function uploadToGitCode({ repo, token, tag, title, body, prerelease, artifacts }) {
  const apiBase = (process.env.GITCODE_API_BASE || "https://api.gitcode.com/api/v5").replace(/\/+$/, "");
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: "application/json",
    "Content-Type": "application/json"
  };

  // 1. 创建或复用 Release
  const createRes = await fetch(`${apiBase}/repos/${repo}/releases`, {
    method: "POST",
    headers,
    body: JSON.stringify({
      tag_name: tag,
      name: title || `Release ${tag}`,
      body: body || "",
      prerelease: Boolean(prerelease),
      draft: false
    })
  });
  if (!createRes.ok && createRes.status !== 409 && createRes.status !== 422) {
    throw new Error(`GitCode 创建 Release 失败：HTTP ${createRes.status}`);
  }

  // 2. 获取预签名 upload_url 并 PUT 上传二进制附件
  const uploadedUrls = new Map();
  for (const item of artifacts) {
    const signRes = await fetch(
      `${apiBase}/repos/${repo}/releases/${encodeURIComponent(tag)}/upload_url?file_name=${encodeURIComponent(item.fileName)}`,
      { method: "GET", headers }
    );
    if (!signRes.ok) {
      throw new Error(`GitCode 获取附件 upload_url 失败 (${item.fileName})：HTTP ${signRes.status}`);
    }
    const signData = await signRes.json();
    const uploadUrl = String(signData.url || signData.upload_url || "");
    if (!uploadUrl) {
      throw new Error(`GitCode 返回空 upload_url (${item.fileName})`);
    }
    const extraHeaders = typeof signData.headers === "object" && signData.headers ? signData.headers : {};
    const fileBuf = fs.readFileSync(item.filePath);
    const putRes = await fetch(uploadUrl, {
      method: "PUT",
      headers: {
        ...extraHeaders,
        "Content-Length": String(fileBuf.length)
      },
      body: fileBuf
    });
    if (!putRes.ok) {
      throw new Error(`GitCode 上传附件失败 (${item.fileName})：HTTP ${putRes.status}`);
    }
    uploadedUrls.set(item.abi, `https://gitcode.com/${repo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(item.fileName)}`);
  }
  return uploadedUrls;
}

/** 构造向后兼容 1.0.6.x 老客户端与新版多源客户端的完整 version.json 载荷。 */
export function buildReleaseManifest({
  versionCode,
  versionName,
  channel,
  updateType,
  title,
  updateContent,
  releaseDate,
  forceUpdate,
  minSupportedVersionCode,
  downloadPageUrl,
  artifacts,
  verifiedMirrorsByAbi
}) {
  const safeType = COMPATIBLE_UPDATE_TYPES.has(updateType) ? updateType : "standard";
  const universalArtifact = artifacts.find((item) => item.abi === "universal") || artifacts[0];
  if (!universalArtifact) {
    throw new Error("未找到 universal APK 产物");
  }
  const universalMirrors = verifiedMirrorsByAbi.get(universalArtifact.abi) || [];
  if (!universalMirrors.length) {
    throw new Error("universal APK 没有任何通过验活的公开直链，中止发布");
  }

  const abiPackages = {};
  for (const item of artifacts) {
    if (item.abi === "universal") continue;
    const mirrors = verifiedMirrorsByAbi.get(item.abi) || [];
    if (!mirrors.length) continue;
    abiPackages[item.abi] = {
      sha256: item.sha256.toUpperCase(),
      fileSize: item.fileSize,
      mirrors
    };
  }

  return {
    versionCode: Number(versionCode),
    versionName: String(versionName),
    title: title || `Dawn Course ${versionName}`,
    type: safeType,
    updateContent: updateContent || "",
    downloadUrl: universalMirrors[0].url,
    date: releaseDate || new Date().toISOString().slice(0, 10),
    sha256: universalArtifact.sha256.toUpperCase(),
    forceUpdate: Boolean(forceUpdate),
    fileSize: universalArtifact.fileSize,
    minSupportedVersionCode: Math.max(0, Number(minSupportedVersionCode || 0) || 0),
    downloadPageUrl: downloadPageUrl || "https://yyh163.xyz/download",
    channel: channel === "beta" ? "beta" : "stable",
    mirrors: universalMirrors,
    abiPackages
  };
}

function parseCliArgs(argv) {
  const opts = {};
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i];
    if (!token.startsWith("--")) continue;
    const key = token.slice(2);
    const next = argv[i + 1];
    if (next && !next.startsWith("--")) {
      opts[key] = next;
      i += 1;
    } else {
      opts[key] = "true";
    }
  }
  return opts;
}

async function runCli() {
  const args = parseCliArgs(process.argv.slice(2));
  const inputDir = args["input-dir"] || "app/build/outputs/apk/release";
  const outputDir = args["output-dir"] || "dist-release";
  const tag = args.tag || process.env.RELEASE_TAG || "";
  const versionCode = Number(args["version-code"] || process.env.VERSION_CODE || 0);
  const versionName = args["version-name"] || process.env.VERSION_NAME || tag;
  const channel = (args.channel || (tag.includes("-beta") ? "beta" : "stable")).toLowerCase();
  const updateType = args["update-type"] || "standard";
  const title = args.title || `Dawn Course ${versionName}`;
  const updateContent = args.notes || (args["notes-file"] && fs.existsSync(args["notes-file"]) ? fs.readFileSync(args["notes-file"], "utf8") : "");
  const forceUpdate = args["force-update"] === "true";
  const minSupportedVersionCode = Number(args["min-supported-version-code"] || 0);
  const rolloutPercent = Math.max(1, Math.min(100, Number(args["rollout-percent"] || 100)));
  const autoActivate = args["auto-activate"] !== "false";
  const downloadPageUrl = process.env.APP_DOWNLOAD_PAGE_URL || "https://yyh163.xyz/download";
  const githubRepo = args["github-repo"] || process.env.GITHUB_REPOSITORY || "";
  const skipVerify = args["skip-verify"] === "true";

  if (!tag || !versionCode) {
    throw new Error("必须传入 --tag 与 --version-code");
  }

  const artifacts = prepareReleaseArtifacts(inputDir, outputDir, tag);
  if (!artifacts.length) {
    throw new Error(`在 ${inputDir} 未找到任何 .apk 产物`);
  }
  console.log(`[release] 已规范化 ${artifacts.length} 个 APK 产物：`, artifacts.map((a) => `${a.fileName} (${a.fileSize}B)`));

  // 按方案 A 国内优先级收集候选直链：1. CNB -> 2. GitCode -> 3. GitHub
  const candidateMirrorsByAbi = new Map();
  for (const item of artifacts) candidateMirrorsByAbi.set(item.abi, []);

  // 1. 腾讯云 CNB（国内主力）
  const cnbRepo = (process.env.CNB_REPO || "").trim();
  const cnbToken = (process.env.CNB_TOKEN || "").trim();
  if (cnbRepo && cnbToken) {
    try {
      const map = await uploadToCnb({
        repo: cnbRepo,
        token: cnbToken,
        tag,
        title,
        body: updateContent,
        prerelease: channel === "beta",
        artifacts
      });
      for (const [abi, url] of map.entries()) {
        candidateMirrorsByAbi.get(abi)?.push({ label: "CNB 国内高速", url, provider: "cnb", priority: 10 });
      }
      console.log(`[release] CNB 同步完成 (${cnbRepo})`);
    } catch (error) {
      console.warn(`[release] WARN: CNB 同步失败，将继续尝试其他源：${error instanceof Error ? error.message : String(error)}`);
    }
  } else {
    console.log("[release] 未配置 CNB_REPO / CNB_TOKEN，跳过 CNB 推送");
  }

  // 2. GitCode（国内备源）
  const gitcodeRepo = (process.env.GITCODE_REPO || "").trim();
  const gitcodeToken = (process.env.GITCODE_TOKEN || "").trim();
  if (gitcodeRepo && gitcodeToken) {
    try {
      const map = await uploadToGitCode({
        repo: gitcodeRepo,
        token: gitcodeToken,
        tag,
        title,
        body: updateContent,
        prerelease: channel === "beta",
        artifacts
      });
      for (const [abi, url] of map.entries()) {
        candidateMirrorsByAbi.get(abi)?.push({ label: "GitCode 国内备用", url, provider: "gitcode", priority: 20 });
      }
      console.log(`[release] GitCode 同步完成 (${gitcodeRepo})`);
    } catch (error) {
      console.warn(`[release] WARN: GitCode 同步失败，将继续尝试其他源：${error instanceof Error ? error.message : String(error)}`);
    }
  } else {
    console.log("[release] 未配置 GITCODE_REPO / GITCODE_TOKEN，跳过 GitCode 推送");
  }

  // 3. GitHub Releases（由前一步 action-gh-release 上传）
  if (githubRepo) {
    for (const item of artifacts) {
      candidateMirrorsByAbi.get(item.abi)?.push({
        label: "GitHub Releases",
        url: `https://github.com/${githubRepo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(item.fileName)}`,
        provider: "github",
        priority: 30
      });
    }
  }

  // 上线前公开直链匿名验活门禁
  const verifiedMirrorsByAbi = new Map();
  for (const item of artifacts) {
    const candidates = candidateMirrorsByAbi.get(item.abi) || [];
    const passed = [];
    for (const mirror of candidates) {
      if (skipVerify) {
        passed.push(mirror);
        continue;
      }
      const probe = await verifyPublicApkUrl(mirror.url, item.sha256);
      if (probe.ok) {
        console.log(`[verify] PASS ${item.abi} | ${mirror.provider} | ${probe.latencyMs}ms | ${mirror.url}`);
        passed.push(mirror);
      } else {
        console.warn(`[verify] FAIL ${item.abi} | ${mirror.provider} | ${probe.reason} | ${mirror.url}`);
      }
    }
    verifiedMirrorsByAbi.set(item.abi, passed);
  }

  const manifest = buildReleaseManifest({
    versionCode,
    versionName,
    channel,
    updateType,
    title,
    updateContent,
    releaseDate: new Date().toISOString().slice(0, 10),
    forceUpdate,
    minSupportedVersionCode,
    downloadPageUrl,
    artifacts,
    verifiedMirrorsByAbi
  });

  const manifestPath = path.join(outputDir, "version.json");
  fs.writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`, "utf8");
  console.log(`[release] 已生成验活后的 version.json -> ${manifestPath}`);

  // 4. 自动同步至自建 Dawn Course 运维后端（入库 + 触发静态兜底刷新）
  const syncUrl = (process.env.APP_RELEASE_SYNC_URL || "").trim();
  const syncToken = (process.env.APP_RELEASE_SYNC_TOKEN || "").trim();
  if (syncUrl && syncToken) {
    const res = await fetch(syncUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${syncToken}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        versionCode: manifest.versionCode,
        versionName: manifest.versionName,
        channel: manifest.channel,
        updateType: manifest.type,
        title: manifest.title,
        updateContent: manifest.updateContent,
        releaseDate: manifest.date,
        forceUpdate: manifest.forceUpdate,
        minSupportedVersionCode: manifest.minSupportedVersionCode,
        downloadPageUrl: manifest.downloadPageUrl,
        universalSha256: manifest.sha256,
        universalFileSize: manifest.fileSize,
        mirrors: manifest.mirrors,
        abiPackages: manifest.abiPackages,
        rolloutPercent,
        autoActivate
      })
    });
    const text = await res.text();
    if (!res.ok) {
      throw new Error(`同步自建运维后端失败：HTTP ${res.status} ${text}`);
    }
    console.log(`[release] 已成功同步到自建运维后端 (${syncUrl})`);
  } else {
    console.log("[release] 未配置 APP_RELEASE_SYNC_URL / APP_RELEASE_SYNC_TOKEN，跳过自建运维后端同步");
  }
}

const isEntrypoint = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) {
  runCli().catch((error) => {
    console.error(`[release] ERROR: ${error instanceof Error ? error.stack || error.message : String(error)}`);
    process.exit(1);
  });
}
