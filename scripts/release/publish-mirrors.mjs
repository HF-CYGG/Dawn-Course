#!/usr/bin/env node
/**
 * 文件说明：Dawn Course 方案 A（CNB + GitCode + GitHub）多源自动分发、匿名直链验活与元数据同步脚本。
 *
 * 零第三方依赖（仅使用 Node.js 20+ 内置 API），由 GitHub Actions `android-release.yml` 调用，也可本地演练。
 * 正式发布生成 GitHub 旧版清单。国内镜像只消费已发布的 GitHub 正式附件，逐个核对官方摘要、证书和匿名整包下载。
 * 自建运维后端由独立入口同步，签名静态候选清单由既有候选发布流程处理。
 */

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const COMPATIBLE_UPDATE_TYPES = new Set(["standard", "bugfix", "security", "feature", "major"]);
const RELEASE_ABIS = ["universal", "arm64-v8a", "armeabi-v7a"];
// Git 已确认标签后，Release API 的读视图仍可能暂未看到该标签。
const TAG_API_RECHECK_DELAYS_MS = [0, 5000, 15000, 40000];
const OFFICIAL_TAG_REF = "refs/dawn-release/source";
// 与项目正式签名规则一致。限制 apksigner 通过时接受的唯一证书。
const RELEASE_CERT_SHA256 = "1d4403d318dd5b8b6c2685b5afb069fb430c6753eba0db9b855d4a9bbbc24de5";

/** 计算本地文件 SHA-256（小写 64 位十六进制）与文件大小。 */
export function hashFileSha256(filePath) {
  const hash = crypto.createHash("sha256");
  const fd = fs.openSync(filePath, "r");
  const buffer = Buffer.allocUnsafe(1024 * 1024);
  let fileSize = 0;
  try {
    for (let count; (count = fs.readSync(fd, buffer, 0, buffer.length, null)) > 0;) {
      hash.update(buffer.subarray(0, count));
      fileSize += count;
    }
  } finally {
    fs.closeSync(fd);
  }
  return { sha256: hash.digest("hex").toLowerCase(), fileSize };
}

/** 识别 Gradle 分包产物对应的架构标签（universal / arm64-v8a / armeabi-v7a）。 */
export function detectApkAbi(fileName) {
  const lower = String(fileName || "").toLowerCase();
  if (lower.startsWith("dawncourse-")) {
    return [...RELEASE_ABIS, "x86_64", "x86"].find((abi) => lower.endsWith(`-${abi}.apk`)) || "universal";
  }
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
    const canonicalName = buildCanonicalApkName(tag, abi);
    if (seenAbis.has(abi)) throw new Error(`APK ABI 重复（${abi}）`);
    if (name.startsWith("DawnCourse-") && name !== canonicalName) {
      throw new Error("已规范化的 APK 文件名与目标发布标签不一致");
    }
    seenAbis.add(abi);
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
 * 1. 验证 HTTP 200 或 206；
 * 2. 验证前 4 字节为合法 ZIP/APK 头（识破 Gitee/代理登录拦截 HTML 页）；
 * 3. 流式计算完整响应 SHA-256，必须与本地签名产物 100% 一致。
 */
export async function verifyPublicApkUrl(url, expectedSha256, timeoutMs = 45000, expectedSize, requireZip = true) {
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
    if (![200, 206].includes(response.status) || (!response.body && (expectedSize !== 0 || requireZip))) {
      await response.body?.cancel();
      return { ok: false, url, status: response.status, latencyMs: Date.now() - startedAt, reason: `HTTP ${response.status}` };
    }
    const hash = crypto.createHash("sha256");
    let header = Buffer.alloc(0);
    let totalBytes = 0;
    for await (const chunk of response.body ?? []) {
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
    if (requireZip && !zipOk) {
      return {
        ok: false,
        url,
        status: response.status,
        latencyMs: Date.now() - startedAt,
        reason: "响应不是合法 ZIP/APK（疑似登录页或防盗链拦截）"
      };
    }
    const actualSha256 = hash.digest("hex").toLowerCase();
    if (actualSha256 !== expectedSha256.toLowerCase() || (expectedSize !== undefined && totalBytes !== expectedSize)) {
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
  } catch {
    return {
      ok: false,
      url,
      status: 0,
      latencyMs: Date.now() - startedAt,
      reason: "匿名下载请求失败或超时"
    };
  } finally {
    clearTimeout(timer);
  }
}

/** 确认远端端点使用 HTTPS，拒绝带用户信息的 URL。 */
function httpsUrl(value, operation, base) {
  const url = typeof value === "string" && value && URL.canParse(value, base) ? new URL(value, base) : null;
  if (!url || url.protocol !== "https:" || url.username || url.password) {
    throw new Error(`${operation}返回了无效的 HTTPS 地址`);
  }
  return url;
}

/** 从仓库标识构造路径，防止仓库配置改变 API 主机或路径层级。 */
function repoPath(repo) {
  const segments = repo.split("/");
  if (segments.length < 2 || segments.some((part) => !/^[a-zA-Z0-9_-][a-zA-Z0-9._-]*$/.test(part))) {
    throw new Error("仓库标识必须使用 owner/repo 格式");
  }
  return segments.join("/");
}

/** 镜像 Git endpoint 仅由固定站点主机及已检查的仓库路径构造。 */
function mirrorGitEndpoint(provider, repo) {
  const repository = repoPath(repo);
  if (repository.toLowerCase().endsWith(".git")) throw new Error("镜像仓库标识不应包含 .git 后缀");
  if (provider === "cnb") return `https://cnb.cool/${repository}.git`;
  if (provider === "gitcode" && repository.split("/").length === 2) return `https://gitcode.com/${repository}.git`;
  throw new Error("国内镜像 Git 主机或仓库标识无效");
}

/**
 * 确认镜像 Tag 指向官方提交，缺失时原样推送当前 Release 的一个 Tag。
 * 来源仓必须有官方 Tag 原始对象及完整历史。目标 Tag 竞态冲突时复查提交，不覆盖现存 Tag。
 */
export function ensureMirrorTag({ provider, repo, token, gitUsername, tag, commit, sourceDir }, execute = spawnSync) {
  requireReleaseTag(tag);
  if (!sourceDir || !/^[a-f0-9]{40}$/.test(commit)) throw new Error("缺少官方 Tag 的 Git 源或提交");
  const endpoint = mirrorGitEndpoint(provider, repo);
  const username = provider === "cnb" ? "cnb" : gitUsername?.trim() || repo.split("/")[0];
  if (!/^[a-zA-Z0-9_-][a-zA-Z0-9._-]*$/.test(username) || !token) throw new Error("镜像 Git 凭据未配置");
  const env = {
    PATH: process.env.PATH,
    SystemRoot: process.env.SystemRoot,
    GIT_CONFIG_NOSYSTEM: "1",
    GIT_CONFIG_GLOBAL: process.platform === "win32" ? "NUL" : "/dev/null",
    GIT_TERMINAL_PROMPT: "0",
    GIT_ALLOW_PROTOCOL: "https"
  };
  const runGit = (args, gitEnv = env) =>
    execute("git", args, { cwd: sourceDir, env: gitEnv, encoding: "utf8", timeout: 180000 });
  const shallow = runGit(["rev-parse", "--is-shallow-repository"]);
  const source = runGit(["rev-parse", "--verify", `${OFFICIAL_TAG_REF}^{commit}`]);
  if (shallow.status !== 0 || shallow.stdout?.trim() !== "false" || source.status !== 0 || source.stdout?.trim() !== commit) {
    throw new Error("Git 源为浅仓或官方 Tag 已变更，停止镜像同步");
  }

  // SAFETY: 认证头只存在于精确 HTTPS 仓库请求的 Git 子进程环境，禁止跟随重定向。
  const authEnv = {
    ...env,
    GIT_CONFIG_COUNT: "2",
    GIT_CONFIG_KEY_0: `http.${endpoint}.extraHeader`,
    GIT_CONFIG_VALUE_0: `Authorization: Basic ${Buffer.from(`${username}:${token}`).toString("base64")}`,
    GIT_CONFIG_KEY_1: "http.followRedirects",
    GIT_CONFIG_VALUE_1: "false"
  };
  const tagRef = `refs/tags/${tag}`;
  const peeledRef = `${tagRef}^{}`;
  const readMirrorCommit = () => {
    const result = runGit(["ls-remote", "--", endpoint, tagRef, peeledRef], authEnv);
    if (result.status !== 0) throw new Error("无法读取目标 Git 仓的 Tag，请核对仓库地址和 Git 权限");
    const refs = new Map();
    for (const line of result.stdout.trim().split("\n")) {
      const [sha, ref] = line.trim().split("\t");
      if (ref !== tagRef && ref !== peeledRef) continue;
      if (!/^[a-f0-9]{40}$/.test(sha) || refs.has(ref)) throw new Error("镜像 Git Tag 返回的对象无效");
      refs.set(ref, sha);
    }
    if (refs.has(peeledRef) && !refs.has(tagRef)) throw new Error("镜像 Git Tag 缺少原始对象");
    return refs.get(peeledRef) ?? refs.get(tagRef);
  };
  const existing = readMirrorCommit();
  if (existing === commit) return;
  if (existing) throw new Error("镜像仓同名 Tag 指向其他提交");

  const push = runGit(["push", "--no-follow-tags", "--recurse-submodules=no", "--", endpoint, `${OFFICIAL_TAG_REF}:${tagRef}`], authEnv);
  const confirmed = readMirrorCommit();
  if (confirmed === commit) return;
  if (confirmed) throw new Error("镜像仓同名 Tag 指向其他提交");
  if (push.status !== 0) throw new Error("镜像 Git 拒绝写入此 Tag，请核对令牌、标签保护和空仓策略");
  throw new Error("镜像 Git 推送后未能确认目标 Tag");
}

/** 请求使用凭据的端点；错误只包含固定操作和状态，避免响应体、回调链接或令牌进入日志。 */
async function releaseRequest(url, operation, options = {}, timeoutMs = 30000) {
  try {
    return await fetch(url, { redirect: "error", ...options, signal: AbortSignal.timeout(timeoutMs) });
  } catch {
    throw new Error(`${operation}请求失败或超时`);
  }
}

/** 读取供应商 JSON，屏蔽解析错误中可能出现的原始内容。 */
async function releaseJson(response, operation) {
  if (!response.ok) {
    await response.body?.cancel();
    throw new Error(`${operation}失败（HTTP ${response.status}）`);
  }
  try {
    return await response.json();
  } catch {
    throw new Error(`${operation}返回了无效的 JSON`);
  }
}

/** 优先复用目标 Tag 的 Release；创建冲突后通过同一标签重新查询。 */
async function resolveMirrorRelease({ url, lookupUrl, headers, form, provider }) {
  const lookup = `${provider} 查询 Release`;
  const existing = await releaseRequest(lookupUrl, lookup, { headers });
  if (existing.status !== 404) return releaseJson(existing, lookup);
  await existing.body?.cancel();

  const create = `${provider} 创建 Release`;
  const created = await releaseRequest(url, create, { method: "POST", headers, body: JSON.stringify(form) });
  if (created.ok) return releaseJson(created, create);
  if ([400, 409, 422].includes(created.status)) {
    await created.body?.cancel();
    return releaseJson(await releaseRequest(lookupUrl, lookup, { headers }), lookup);
  }
  return releaseJson(created, create);
}

/** 按标签回读原始标题和说明，避免复用旧 Release 时误报一致。 */
async function verifyMirrorReleaseText({ lookupUrl, headers, provider, tag, expectedTitle, expectedBody }) {
  const operation = `${provider} 回读 Release`;
  const release = await releaseJson(await releaseRequest(lookupUrl, operation, { headers }), operation);
  const sameText = (actual, expected) => typeof actual === "string" && typeof expected === "string"
    && actual.replace(/\r\n/g, "\n") === expected.replace(/\r\n/g, "\n");
  if (release?.tag_name !== tag || !sameText(release.name, expectedTitle) ||
      !sameText(release.body === null ? "" : release.body, expectedBody)) {
    throw new Error(`${provider} Release 标题或说明与 GitHub 不一致`);
  }
  console.log(`[verify] ${provider} Release 标题和说明一致`);
}

/** 上传同一份官方 APK。预签名请求只使用该上传地址所需的头。 */
async function putApk(url, item, headers, provider) {
  const operation = `${provider} 上传 ${item.fileName}`;
  const response = await releaseRequest(httpsUrl(url, operation), operation, {
    method: "PUT",
    headers: { ...headers, "Content-Length": String(item.fileSize) },
    body: fs.createReadStream(item.filePath),
    duplex: "half"
  }, 180000);
  await response.body?.cancel();
  if (!response.ok) throw new Error(`${operation}失败（HTTP ${response.status}）`);
}

/** 通过公开直链核对整包。只重试发布传播和临时网络故障。 */
async function probeApk(url, item, attempts = 3) {
  let result;
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    result = await verifyPublicApkUrl(url, item.sha256, 45000, item.fileSize, /\.apk$/i.test(item.fileName));
    if (result.ok || ![0, 404, 408, 429, 500, 502, 503, 504].includes(result.status)) break;
    if (attempt < attempts) await delay(2000);
  }
  return result;
}

/** 独立验活每个 ABI，避免后一个附件失败时丢弃已经可用的链接。 */
async function publishMirrorAssets({ provider, release, artifacts, downloadUrl, upload }) {
  const existing = new Set((release.assets ?? []).map(({ name }) => name));
  const verified = new Map();
  for (const item of artifacts) {
    const url = downloadUrl(item);
    const initial = await probeApk(url, item, 1);
    if (initial.ok) {
      verified.set(item.fileName, url);
      continue;
    }
    if (existing.has(item.fileName) || ![403, 404].includes(initial.status)) {
      console.warn(`[verify] ${provider} ${item.fileName} 已存在或状态不可确认：${initial.reason}`);
      continue;
    }
    try {
      await upload(item);
    } catch (error) {
      console.warn(`[release] ${provider} ${item.fileName}：${error.message}`);
    }
    // 上传超时或返回冲突时，公开附件仍可能已经写入。只以完整字节校验为准。
    const result = await probeApk(url, item);
    if (result.ok) {
      verified.set(item.fileName, url);
    } else {
      console.warn(`[verify] ${provider} ${item.fileName}：${result.reason}`);
    }
  }
  return verified;
}

/** 等待 Release API 看见 Git 已确认的 Tag。权限错误与提交冲突立即退出。 */
async function waitForTagApi(check, missingMessage) {
  for (const waitMs of TAG_API_RECHECK_DELAYS_MS) {
    if (waitMs) await delay(waitMs);
    if (await check()) return;
  }
  throw new Error(missingMessage);
}

/** 向 CNB 写入目标标签的 APK，并返回通过匿名整包校验的直链。 */
export async function uploadToCnb({ repo, token, tag, commit, title, body, expectedTitle = title, expectedBody = body, prerelease, updateLatest, artifacts }) {
  const provider = "CNB";
  const base = httpsUrl(process.env.CNB_API_BASE || "https://api.cnb.cool", provider).href.replace(/\/+$/, "");
  const repository = repoPath(repo);
  const api = `${base}/${repository}/-`;
  const tagPath = encodeURIComponent(tag);
  const headers = { Authorization: `Bearer ${token}`, Accept: "application/json", "Content-Type": "application/json" };
  const findTag = async () => {
    const operation = "CNB 核对镜像 Tag";
    const response = await releaseRequest(`${api}/git/tags/${tagPath}`, operation, { headers });
    if (response.status === 404) {
      await response.body?.cancel();
      return false;
    }
    const remoteTag = await releaseJson(response, operation);
    if (remoteTag?.name !== tag || remoteTag.commit?.sha !== commit) {
      throw new Error("CNB 镜像 Tag 未指向 GitHub 正式发布提交");
    }
    return true;
  };

  await waitForTagApi(findTag, "CNB API 尚未读到 Git 已确认的 Tag，可按同一 Tag 补跑");

  const release = await resolveMirrorRelease({
    url: `${api}/releases`,
    lookupUrl: `${api}/releases/tags/${tagPath}`,
    headers,
    form: {
      tag_name: tag, target_commitish: commit, name: title, body, prerelease, draft: false,
      ...(!updateLatest ? { make_latest: "false" } : {})
    },
    provider
  });
  if (release?.tag_name !== tag || !release.id || release.draft) {
    throw new Error("CNB 未返回目标 Tag 的已发布 Release");
  }
  await verifyMirrorReleaseText({ lookupUrl: `${api}/releases/tags/${tagPath}`, headers, provider, tag, expectedTitle, expectedBody });
  const releaseUrl = `${api}/releases/${encodeURIComponent(release.id)}`;
  return publishMirrorAssets({
    provider, release, artifacts,
    downloadUrl: (item) => `https://cnb.cool/${repository}/-/releases/download/${tagPath}/${encodeURIComponent(item.fileName)}`,
    upload: async (item) => {
      const sign = "CNB 获取附件上传地址";
      const signed = await releaseJson(await releaseRequest(`${releaseUrl}/asset-upload-url`, sign, {
        method: "POST", headers, body: JSON.stringify({ asset_name: item.fileName, size: item.fileSize, overwrite: false })
      }), sign);
      const confirm = httpsUrl(signed?.verify_url, "CNB 获取附件确认地址", base);
      const confirmPrefix = new URL(`${releaseUrl}/asset-upload-confirmation/`);
      // SAFETY: 确认 URL 由服务端返回，访问令牌只能发给本次 Release 对应的 CNB API。
      if (confirm.origin !== confirmPrefix.origin || !confirm.pathname.startsWith(confirmPrefix.pathname)) {
        throw new Error("CNB 附件确认地址不属于目标 Release");
      }
      await putApk(signed.upload_url, item, { "Content-Type": /\.apk$/i.test(item.fileName) ? "application/vnd.android.package-archive" : "application/octet-stream" }, provider);
      const response = await releaseRequest(confirm, "CNB 确认附件上传", { method: "POST", headers });
      await response.body?.cancel();
      if (!response.ok) throw new Error(`CNB 确认附件上传失败（HTTP ${response.status}）`);
    }
  });
}

/** 确认 GitCode API 已读到精确同步的 Tag，避免在默认分支隐式创建标签。 */
async function findGitCodeTag(api, headers, tag, commit) {
  const operation = "GitCode 查询镜像 Tag";
  for (let page = 1; ; page += 1) {
    const url = `${api}/tags?page=${page}&per_page=100`;
    const tags = await releaseJson(await releaseRequest(url, operation, { headers }), operation);
    if (!Array.isArray(tags)) throw new Error("GitCode Tag 列表格式无效");
    const match = tags.find((entry) => entry.name === tag);
    if (match) {
      if (match.commit?.sha !== commit) throw new Error("GitCode 镜像 Tag 未指向 GitHub 正式发布提交");
      return true;
    }
    if (tags.length < 100) return false;
  }
}

/** 向 GitCode 写入已同步标签的 APK，并返回通过匿名整包校验的直链。 */
export async function uploadToGitCode({ repo, token, tag, commit, title, body, expectedTitle = title, expectedBody = body, prerelease, updateLatest, artifacts }) {
  const provider = "GitCode";
  const base = httpsUrl(process.env.GITCODE_API_BASE || "https://api.gitcode.com/api/v5", provider).href.replace(/\/+$/, "");
  const api = `${base}/repos/${repoPath(repo)}`;
  const tagPath = encodeURIComponent(tag);
  const headers = { Authorization: `Bearer ${token}`, Accept: "application/json", "Content-Type": "application/json" };
  await waitForTagApi(() => findGitCodeTag(api, headers, tag, commit),
    "GitCode API 尚未读到 Git 已确认的 Tag，可按同一 Tag 补跑");
  const status = prerelease ? "pre" : updateLatest ? "latest" : undefined;
  const release = await resolveMirrorRelease({
    url: `${api}/releases`,
    lookupUrl: `${api}/releases/tags/${tagPath}`,
    headers,
    form: { tag_name: tag, target_commitish: commit, name: title, body, release_status: status },
    provider
  });
  if (release?.tag_name !== tag) throw new Error("GitCode 未返回目标 Tag 的 Release");
  await verifyMirrorReleaseText({ lookupUrl: `${api}/releases/tags/${tagPath}`, headers, provider, tag, expectedTitle, expectedBody });

  const releaseUrl = `${api}/releases/${tagPath}`;
  return publishMirrorAssets({
    provider, release, artifacts,
    downloadUrl: (item) => `${releaseUrl}/attach_files/${encodeURIComponent(item.fileName)}/download`,
    upload: async (item) => {
      const sign = "GitCode 获取附件上传地址";
      const signUrl = `${releaseUrl}/upload_url?file_name=${encodeURIComponent(item.fileName)}`;
      const signed = await releaseJson(await releaseRequest(signUrl, sign, { headers }), sign);
      const requiredHeaders = ["content-type", "x-obs-meta-project-id", "x-obs-acl", "x-obs-callback"];
      const signedHeaders = Object.entries(signed?.headers ?? {});
      const uploadHeaders = {};
      for (const name of requiredHeaders) {
        const value = signedHeaders.find(([key]) => key.toLowerCase() === name)?.[1];
        if (typeof value !== "string" || !value) throw new Error("GitCode 上传地址缺少必需的对象存储请求头");
        uploadHeaders[name] = value;
      }
      await putApk(signed.url, item, uploadHeaders, provider);
    }
  });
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
  const universalArtifact = artifacts.find((item) => item.abi === "universal");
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

export function parseCliArgs(argv) {
  const opts = {};
  for (let i = 0; i < argv.length; i += 1) {
    const token = argv[i];
    if (!token.startsWith("--")) continue;
    const equal = token.indexOf("=");
    if (equal !== -1) {
      opts[token.slice(2, equal)] = token.slice(equal + 1);
      continue;
    }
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

/** 核对发布标签，确保引用与附件路径使用同一个安全名称。 */
export function requireReleaseTag(tag) {
  if (typeof tag !== "string" || !tag || /[\x00-\x20\x7f]/.test(tag) ||
      spawnSync("git", ["check-ref-format", `refs/tags/${tag}`], { stdio: "ignore" }).status !== 0) {
    throw new Error("无效的发布标签");
  }
}

/** 只允许单个原始文件名，防止平台或本地路径解释为其他文件。 */
function requireAssetName(name) {
  if (typeof name !== "string" || !name || name === "." || name === ".." ||
      /[\/\\\x00-\x1f\x7f]/.test(name) || path.basename(name) !== name) {
    throw new Error("GitHub 附件文件名无效");
  }
}

/** 从固定 GitHub API 读取完整清单，避免 Release 内嵌附件列表截断。 */
export async function fetchOfficialRelease({ tag, inputDir, releaseJsonPath, token, autoLatest = false }) {
  requireReleaseTag(tag);
  if (process.env.GITHUB_REPOSITORY !== "HF-CYGG/Dawn-Course" || !token) throw new Error("缺少主仓身份或 GitHub 凭据");
  const base = "https://api.github.com/repos/HF-CYGG/Dawn-Course";
  const headers = { Authorization: `Bearer ${token}`, Accept: "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28" };
  const readJson = async (url, operation) => releaseJson(await releaseRequest(url, operation, { headers }), operation);
  const readRelease = () => readJson(`${base}/releases/tags/${encodeURIComponent(tag)}`, "GitHub 查询 Release");
  const list = async (id) => {
    const assets = [];
    for (let page = 1; ; page += 1) {
      const url = `${base}/releases/${id}/assets?per_page=100&page=${page}`;
      const response = await releaseRequest(url, "GitHub 查询附件", { headers });
      const link = response.headers.get("link") ?? "";
      const next = /<[^>]+>\s*;\s*rel="?next"?(?:\s*[,;]|\s*$)/i.test(link);
      if (/rel="?next"?/i.test(link) && !next) throw new Error("GitHub 附件分页链接无效");
      const entries = await releaseJson(response, "GitHub 查询附件");
      if (!Array.isArray(entries) || entries.length > 100) throw new Error("GitHub 附件分页格式无效");
      assets.push(...entries);
      if (!next) return assets;
      if (page >= 10000) throw new Error("GitHub 附件分页超出限制");
    }
  };
  const release = await readRelease();
  if (!Number.isSafeInteger(release.id) || release.id <= 0 || release.tag_name !== tag || release.draft !== false ||
      !release.published_at || typeof release.prerelease !== "boolean" ||
      (release.name !== null && typeof release.name !== "string") || (release.body !== null && typeof release.body !== "string")) {
    throw new Error("GitHub 发布资料不完整或不属于目标标签");
  }
  const assets = await list(release.id);
  const names = new Set();
  const ids = new Set();
  fs.mkdirSync(inputDir, { recursive: true });
  for (const asset of assets) {
    requireAssetName(asset.name);
    if (!Number.isSafeInteger(asset.id) || asset.id <= 0 || ids.has(asset.id) || names.has(asset.name) ||
        asset.state !== "uploaded" || !Number.isSafeInteger(asset.size) || asset.size < 0 ||
        !/^sha256:[a-f0-9]{64}$/i.test(asset.digest ?? "")) throw new Error(`GitHub 附件清单无效（${asset.name}）`);
    ids.add(asset.id);
    names.add(asset.name);
    const target = path.join(inputDir, asset.name);
    let response = await releaseRequest(`${base}/releases/assets/${asset.id}`, "GitHub 下载附件", {
      headers: { ...headers, Accept: "application/octet-stream" }, redirect: "manual"
    });
    // SAFETY: 跳转对象存储时不传 GitHub 凭据，也不记录预签名 URL。
    for (let redirects = 0; [301, 302, 303, 307, 308].includes(response.status); redirects += 1) {
      if (redirects >= 5) throw new Error(`GitHub 附件跳转过多（${asset.name}）`);
      const location = httpsUrl(response.headers.get("location"), "GitHub 附件跳转");
      await response.body?.cancel();
      try {
        response = await fetch(location, { redirect: "manual", signal: AbortSignal.timeout(180000) });
      } catch {
        throw new Error(`GitHub 附件下载请求失败（${asset.name}）`);
      }
    }
    if (!response.ok || (!response.body && asset.size !== 0)) throw new Error(`GitHub 附件下载失败（${asset.name}，HTTP ${response.status}）`);
    if (response.body) await pipeline(Readable.fromWeb(response.body), fs.createWriteStream(target, { flags: "wx" }));
    else fs.writeFileSync(target, "", { flag: "wx" });
    verifyOfficialAsset(asset, inputDir, asset.name);
  }
  const after = await readRelease();
  const afterAssets = await list(release.id);
  const key = (entry) => JSON.stringify([entry.id, entry.name, entry.state, entry.size, entry.digest]);
  if (after.id !== release.id || after.tag_name !== tag || after.draft !== false || !after.published_at ||
      after.name !== release.name || after.body !== release.body || after.prerelease !== release.prerelease ||
      assets.map(key).sort().join("\n") !== afterAssets.map(key).sort().join("\n")) {
    throw new Error("GitHub Release 或附件清单在下载期间发生变化");
  }
  let mirrorUpdateLatest = false;
  if (autoLatest && !release.prerelease) {
    const operation = "GitHub 查询最新稳定 Release";
    const response = await releaseRequest(`${base}/releases/latest`, operation, { headers });
    if (response.status === 404) {
      await response.body?.cancel();
    } else {
      const latest = await releaseJson(response, operation);
      if (!Number.isSafeInteger(latest?.id) || latest.id <= 0 || latest.draft !== false || latest.prerelease !== false) {
        throw new Error("GitHub 最新稳定 Release 资料无效");
      }
      mirrorUpdateLatest = latest.id === release.id;
    }
  }
  fs.writeFileSync(releaseJsonPath, JSON.stringify({ ...release, assets, mirror_update_latest: mirrorUpdateLatest }));
}

/** 使用项目正式签名证书核对 APK；签名异常中止当前批次。 */
export function verifyReleaseApkSignatures(artifacts, apksigner) {
  if (!apksigner) throw new Error("必须指定 Android SDK apksigner");
  for (const item of artifacts) {
    const result = spawnSync(apksigner, ["verify", "--print-certs", item.filePath], {
      encoding: "utf8",
      env: { ...process.env, LC_ALL: "C" }
    });
    const certs = [...(result.stdout ?? "").matchAll(/^Signer #\d+ certificate SHA-256 digest: ([a-f\d]+)\s*$/gim)];
    if (result.status !== 0 || certs.length !== 1 || certs[0][1].toLowerCase() !== RELEASE_CERT_SHA256) {
      throw new Error(`APK 签名验证失败或与项目正式证书不一致（${item.fileName}）`);
    }
  }
}

/** 核对下载文件与 GitHub Releases API 提供的资产状态、大小及 SHA-256。 */
function verifyOfficialAsset(asset, inputDir, fileName) {
  if (asset?.state !== "uploaded" || !/^sha256:[a-f0-9]{64}$/i.test(asset.digest ?? "")) {
    throw new Error(`GitHub 缺少已上传资产的有效 SHA-256（${fileName}）`);
  }
  const filePath = path.join(inputDir, fileName);
  const { sha256, fileSize } = hashFileSha256(filePath);
  if (asset.size !== fileSize || asset.digest.toLowerCase() !== `sha256:${sha256}`) {
    throw new Error(`下载资产与 GitHub Release 的长度或 SHA-256 不一致（${fileName}）`);
  }
  return { fileName, filePath, sha256, fileSize };
}

/**
 * 读取已公开 Release 的真实 APK，不重命名或写入文件。
 * 规范发布需要三个 ABI 及随包的校验清单。已知历史单包形式依赖官方资产摘要。
 */
export function verifyOfficialReleaseArtifacts(release, inputDir, tag) {
  requireReleaseTag(tag);
  if (release?.tag_name !== tag || release.draft !== false || !release.published_at || !Array.isArray(release.assets)) {
    throw new Error("GitHub 未返回目标 Tag 的已发布 Release");
  }
  const assets = new Map(release.assets.map((asset) => [asset.name, asset]));
  const apks = release.assets.filter(({ name }) => /\.apk$/i.test(name));
  if (apks.length === 1 && apks[0].name === "Dawn.Course.apk") {
    return { legacy: true, artifacts: [{ ...verifyOfficialAsset(apks[0], inputDir, apks[0].name), abi: "universal" }] };
  }

  const checksumName = "checksums.sha256";
  const checksumFile = verifyOfficialAsset(assets.get(checksumName), inputDir, checksumName);
  const artifacts = RELEASE_ABIS.map((abi) => {
    const fileName = buildCanonicalApkName(tag, abi);
    return { ...verifyOfficialAsset(assets.get(fileName), inputDir, fileName), abi };
  });
  const expectedEntries = artifacts.map(({ sha256, fileName }) => `${sha256}  ${fileName}`).sort().join("\n");
  const actualEntries = fs.readFileSync(checksumFile.filePath, "utf8").trimEnd().split(/\r?\n/).sort().join("\n");
  if (apks.length !== artifacts.length || actualEntries !== expectedEntries) {
    throw new Error("GitHub Release 的 APK 列表或 checksums.sha256 与规范产物不一致");
  }
  return { legacy: false, artifacts };
}

/** 按官方原始名称校验所有附件；旧版合约另由原有校验入口严格验证。 */
export function verifyAllOfficialAssets(release, inputDir, tag) {
  requireReleaseTag(tag);
  if (release?.tag_name !== tag || release.draft !== false || !release.published_at || !Array.isArray(release.assets) ||
      (release.name !== null && typeof release.name !== "string") || (release.body !== null && typeof release.body !== "string")) {
    throw new Error("GitHub 发布资料不完整或不属于目标标签");
  }
  const names = new Set();
  return release.assets.map((asset) => {
    requireAssetName(asset.name);
    if (names.has(asset.name)) throw new Error(`GitHub 附件名称重复（${asset.name}）`);
    names.add(asset.name);
    return verifyOfficialAsset(asset, inputDir, asset.name);
  });
}

/** 标题为空值时使用标签展示，正文空值按空字符串发布。 */
export function officialReleaseText(release, tag) {
  return { title: release.name ?? tag, body: release.body ?? "" };
}

/** 校验 GitHub 正式链接，任一 APK 未通过则不写入旧版元数据。 */
async function verifyGithubMirrors(artifacts, tag) {
  const repo = repoPath(process.env.GITHUB_REPOSITORY ?? "");
  const mirrorsByAbi = new Map();
  for (const item of artifacts) {
    const url = `https://github.com/${repo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(item.fileName)}`;
    const result = await probeApk(url, item);
    if (!result.ok) throw new Error(`GitHub ${item.fileName} 未通过匿名验活：${result.reason}`);
    mirrorsByAbi.set(item.abi, [{ label: "GitHub Releases", url, provider: "github", priority: 30 }]);
  }
  return mirrorsByAbi;
}

/** 生成旧版 JSON 的唯一写入入口，供后续独立 GitHub 附件或旧版后台同步。 */
function writeLegacyManifest(outputDir, manifest) {
  fs.mkdirSync(outputDir, { recursive: true });
  fs.writeFileSync(path.join(outputDir, "version.json"), `${JSON.stringify(manifest, null, 2)}\n`, "utf8");
  console.log("[release] 已生成通过整包校验的 version.json");
}

/** 根据官方已上传附件生成 GitHub 自身的旧版清单。 */
async function writeGithubManifest(args, inputDir, outputDir, tag) {
  const versionCode = Number(args["version-code"] || process.env.VERSION_CODE);
  if (!Number.isSafeInteger(versionCode) || versionCode <= 0) throw new Error("必须提供有效的 --version-code");
  const release = JSON.parse(fs.readFileSync(args["github-release-json"], "utf8"));
  const { legacy, artifacts } = verifyOfficialReleaseArtifacts(release, inputDir, tag);
  if (legacy || (release.prerelease ? "beta" : "stable") !== args.channel) {
    throw new Error("GitHub 正式 Release 的 APK 类型或发布通道与当前构建不一致");
  }
  const verifiedMirrorsByAbi = await verifyGithubMirrors(artifacts, tag);
  const versionName = args["version-name"] || process.env.VERSION_NAME || tag;

  writeLegacyManifest(outputDir, buildReleaseManifest({
    versionCode,
    versionName,
    channel: args.channel,
    updateType: args["update-type"] || "standard",
    title: args.title || `Dawn Course ${versionName}`,
    updateContent: args["notes-file"] ? fs.readFileSync(args["notes-file"], "utf8") : "",
    forceUpdate: args["force-update"] === "true",
    minSupportedVersionCode: args["min-supported-version-code"],
    downloadPageUrl: process.env.APP_DOWNLOAD_PAGE_URL,
    artifacts,
    verifiedMirrorsByAbi
  }));
}

/** 核对正式 Release 中旧版元数据对包的绑定，后续只更新通过验活的下载线路。 */
function readOfficialLegacyManifest(release, inputDir, tag, artifacts) {
  const fileName = "version.json";
  const asset = release.assets.find((entry) => entry.name === fileName);
  const version = JSON.parse(fs.readFileSync(verifyOfficialAsset(asset, inputDir, fileName).filePath, "utf8"));
  if (version.versionName !== tag || version.channel !== (release.prerelease ? "beta" : "stable") ||
      !Number.isSafeInteger(version.versionCode) || version.versionCode <= 0) {
    throw new Error("GitHub 旧版元数据与正式 Release 的版本或通道不一致");
  }
  for (const item of artifacts) {
    const metadata = item.abi === "universal" ? version : version.abiPackages?.[item.abi];
    if (metadata?.sha256?.toLowerCase() !== item.sha256 || metadata?.fileSize !== item.fileSize) {
      throw new Error(`GitHub 旧版元数据与官方 APK 不一致（${item.fileName}）`);
    }
  }
  return version;
}

/** 镜像官方 Release 的原始附件；仅自动调用为旧版 API 产生更新后的元数据。 */
async function mirrorOfficialRelease(args, inputDir, outputDir, tag) {
  const release = JSON.parse(fs.readFileSync(args["release-json"], "utf8"));
  const writeLegacy = args["write-legacy"] === "true";
  const allAssets = verifyAllOfficialAssets(release, inputDir, tag);
  const apks = allAssets.filter((item) => /\.apk$/i.test(item.fileName));
  const canonical = apks.some((item) => RELEASE_ABIS.some((abi) => item.fileName === buildCanonicalApkName(tag, abi)));
  const strictRelease = !writeLegacy && canonical ? {
    ...release,
    assets: release.assets.filter((asset) => !/\.apk$/i.test(asset.name) ||
      RELEASE_ABIS.some((abi) => asset.name === buildCanonicalApkName(tag, abi)))
  } : release;
  const strict = writeLegacy || canonical ? verifyOfficialReleaseArtifacts(strictRelease, inputDir, tag) : null;
  if (writeLegacy && strict.legacy) throw new Error("历史单包回填不支持生成旧版元数据");
  if (apks.length) verifyReleaseApkSignatures(apks, args.apksigner);
  const commit = process.env.RELEASE_COMMIT || "";
  if (!/^[a-f0-9]{40}$/.test(commit)) throw new Error("缺少 GitHub 正式发布标签的提交 SHA");

  const artifacts = strict?.artifacts ?? [];
  const version = writeLegacy ? readOfficialLegacyManifest(release, inputDir, tag, artifacts) : null;
  const { title, body } = officialReleaseText(release, tag);
  const verifiedMirrorsByAbi = writeLegacy ? await verifyGithubMirrors(artifacts, tag) : new Map();
  if (!writeLegacy) {
    for (const item of apks) {
      const url = `https://github.com/HF-CYGG/Dawn-Course/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(item.fileName)}`;
      const result = await probeApk(url, item);
      if (!result.ok) throw new Error(`GitHub ${item.fileName} 未通过匿名验活：${result.reason}`);
    }
  }
  const providers = [
    { label: "CNB 国内高速", provider: "cnb", priority: 10, repo: process.env.CNB_REPO, token: process.env.CNB_TOKEN, upload: uploadToCnb },
    { label: "GitCode 国内备用", provider: "gitcode", priority: 20, repo: process.env.GITCODE_REPO, token: process.env.GITCODE_TOKEN, upload: uploadToGitCode }
  ];

  let mirrored = 0;
  let incomplete = false;
  for (const { label, provider, priority, repo, token, upload } of providers) {
    if (!repo?.trim() || !token?.trim()) {
      if (repo?.trim() || token?.trim()) {
        incomplete = true;
        console.warn(`[release] ${provider} 仓库或令牌配置不完整`);
      } else {
        console.log(`[release] 未配置 ${provider}，跳过该镜像`);
      }
      continue;
    }
    try {
      ensureMirrorTag({
        provider, repo: repo.trim(), token: token.trim(), tag, commit,
        sourceDir: args["source-git-dir"], gitUsername: process.env.GITCODE_GIT_USERNAME
      });
      const links = await upload({
        repo: repo.trim(), token: token.trim(), tag, commit, artifacts: allAssets,
        title, body, expectedTitle: title, expectedBody: body,
        prerelease: release.prerelease, updateLatest: writeLegacy || release.mirror_update_latest === true
      });
      if (links.size === allAssets.length) mirrored += 1;
      if (links.size !== allAssets.length) {
        incomplete = true;
        console.warn(`[release] ${provider} 通过验活的附件 ${links.size}/${allAssets.length}`);
      }
      for (const [fileName, url] of links) {
        const item = artifacts.find((entry) => entry.fileName === fileName);
        if (writeLegacy && item) verifiedMirrorsByAbi.get(item.abi).push({ label, url, provider, priority });
        console.log(`[verify] ${provider} ${fileName} 通过完整字节验活`);
      }
    } catch (error) {
      incomplete = true;
      console.warn(`[release] ${provider} 同步失败：${error.message}`);
    }
  }

  if (!mirrored) {
    if (!writeLegacy) throw new Error("没有完整同步的国内镜像 Release");
    console.warn("[release] 国内镜像均不可用，旧版元数据继续使用 GitHub");
  }
  if (version) {
    for (const links of verifiedMirrorsByAbi.values()) links.sort((a, b) => a.priority - b.priority);
    writeLegacyManifest(outputDir, buildReleaseManifest({
      ...version, releaseDate: version.date, updateType: version.type, artifacts, verifiedMirrorsByAbi
    }));
  }
  if (incomplete) {
    // 先让工作流安全同步已验活的旧版清单，再单独报告镜像不完整。
    if (process.env.GITHUB_OUTPUT) {
      fs.appendFileSync(process.env.GITHUB_OUTPUT, "mirrors_incomplete=true\n", "utf8");
    } else {
      process.exitCode = 1;
    }
  }
}

/** 同步已验活的旧版清单，返回是否允许更新面向全量用户的静态兜底。 */
export async function syncLegacyManifest(filePath, args) {
  const rolloutPercent = Math.max(1, Math.min(100, Number(args["rollout-percent"] || 100)));
  const autoActivate = args["auto-activate"] !== "false";
  const fullRollout = autoActivate && rolloutPercent === 100;
  const syncUrl = process.env.APP_RELEASE_SYNC_URL?.trim();
  const syncToken = process.env.APP_RELEASE_SYNC_TOKEN?.trim();
  if (!syncUrl && !syncToken) {
    console.log("[release] 未配置自建运维后端同步");
    return fullRollout;
  }
  if (!syncUrl || !syncToken) throw new Error("自建运维后端同步配置不完整");

  const manifest = JSON.parse(fs.readFileSync(filePath, "utf8"));
  const operation = "同步自建运维后端";
  const response = await releaseRequest(httpsUrl(syncUrl, operation), operation, {
    method: "POST",
    headers: { Authorization: `Bearer ${syncToken}`, "Content-Type": "application/json" },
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
  const result = await releaseJson(response, operation);
  const saved = result?.data?.release;
  if (result?.code !== 0 || saved?.channel !== manifest.channel || saved?.versionCode !== manifest.versionCode ||
      !["draft", "canary", "active"].includes(saved?.status)) {
    throw new Error("自建运维后端未确认本次版本的同步状态");
  }
  console.log("[release] 已同步自建运维后端");
  return fullRollout && saved.status === "active" && Number(saved.rolloutPercent) === 100;
}

async function runCli() {
  const args = parseCliArgs(process.argv.slice(2));
  if (args["sync-version-json"]) {
    const allowFallback = await syncLegacyManifest(args["sync-version-json"], args);
    if (process.env.GITHUB_OUTPUT) {
      fs.appendFileSync(process.env.GITHUB_OUTPUT, `allow_fallback=${allowFallback}\n`, "utf8");
    }
    return;
  }

  const tag = args.tag || process.env.RELEASE_TAG || "";
  requireReleaseTag(tag);
  const inputDir = args["input-dir"] || "app/build/outputs/apk/release";
  const outputDir = args["output-dir"] || "dist-release";
  if (args["fetch-release-json"]) {
    await fetchOfficialRelease({ tag, inputDir, releaseJsonPath: args["fetch-release-json"], token: process.env.GH_TOKEN,
      autoLatest: args["auto-latest"] === "true" });
    return;
  }
  if (args["release-json"]) {
    await mirrorOfficialRelease(args, inputDir, outputDir, tag);
  } else {
    await writeGithubManifest(args, inputDir, outputDir, tag);
  }
}

const isEntrypoint = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) {
  runCli().catch((error) => {
    console.error(`[release] ERROR: ${error.message}`);
    process.exitCode = 1;
  });
}
