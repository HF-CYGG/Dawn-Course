# 学校目录与导入回放

目录位于 `app/src/main/assets/school-directory/directory.json`。填写学校、入口模式、身份、校区、教务类型、官方证据及核对日期。网页入口分别声明可登录的起始源和可采集源。只提供文件的学校不配置采集源。状态与首批样例见 [八校验收表](../../../docs/教务导入八校入口验收表.md)。

从仓库根运行：

```powershell
node feature/import/tools/school-directory.cjs
node feature/import/tools/school-directory.cjs feature/import/tools/school-replay.example.json
node --test feature/import/tools/school-directory.test.cjs
```

数字排程输入仅提供目录 ID 与星期、起止节、起止周、单双周。工具生成合成正方页面。`fixtures/replay-expected.json` 的样例记录来源、维护者、学期和期望列，供正方、强智、青果回放。青果回放加载随包的校区兼容脚本，以同一课段的不同校区和一条完全重复的记录核对保留与去重。真实页面的导航、认证、变体和签名另走应用链路。贡献新样本时仅保留必要选择器及行列结构，替换为合成内容。排除姓名、个人课表原文、学号、口令、URL 查询参数、会话信息和账号截图。

本地预览使用仓库自带解析器读取 UTF-8 HTML，输出只有转义后的课程字段，无活动脚本及外链。打开生成的本地预览 HTML 即可查看解析结果。

```powershell
node feature/import/tools/school-directory.cjs preview kingosoft feature/import/tools/fixtures/kingosoft-campus-list.html "$env:TEMP/dawn-school-preview.html"
```

## 验证、签名与回滚

1. 核对八校表、样本期望列和入口模式，提升 `revision`。完整目录省略 `baseRevision`。增量使用非负十进制整数 `baseRevision`，且低于本次修订，保留该基线供维护者验收。可选 `expiresAt` 使用有效的 UTC RFC3339 时间 `YYYY-MM-DDTHH:mm:ss[.fraction]Z`，如 `2026-12-31T16:00:00Z`。
2. 用 `validate <目录 JSON>` 检查贡献稿。`sign` 也会先校验载荷再读取授权维护者保管的 RSA 私钥。校验和签名使用同一个无 BOM 的 UTF-8 字节序列，可保留排版空白和原键顺序。签名工具会用导出的公钥在本机核对签名，再写入新文件。
3. 客户端当前读取 `https://yyh163.xyz:10000/scripts/school-directory/directory.json`，增量请求可带 `baseRevision`。维护者在授权的环境核对信封和当前修订，应用可继续从随包资产启动。回滚时以更高修订重新签发已验收的内容，保留当前信封、原始载荷与恢复修订。外部发布由维护者另行授权。

```powershell
node feature/import/tools/school-directory.cjs validate app/src/main/assets/school-directory/directory.json
node feature/import/tools/school-directory.cjs sign app/src/main/assets/school-directory/directory.json "$env:DAWN_SCHOOL_SIGNING_PEM" "$env:TEMP/dawn-school-directory.envelope.json"
```

信封包含 `alg`（`rsa-sha256`）、`payload`（已校验的原始 UTF-8 JSON 字节的 Base64）和 `signature`（RSA/SHA-256 签名的 Base64）。脚本 pin 同时指定 `scriptKey`、`releaseId`、`sha256`。验证材料可分享，私钥和本地配置留在维护者环境；普通测试用进程内生成的临时 RSA 密钥。

## 独立上游目录与本地发行校核

`upstream-release/release.cjs` 读取随包八校 V2 全量目录。`draftPath` 可附加上游同步生成的 `catalog-draft.json`，`catalogPath` 可附加其它 V2 全量资料。上一次签名目录和随包基线中的同 ID 入口优先。附加入口只展示 `PENDING` 或 `UNAVAILABLE`，其登录、采集、脚本和文件导入授权均关闭。显式批准的试点可绑定相应的学校脚本 pin。

本地配置包含 `out`（`.codex_tmp` 内的独立暂存目录）、`origin`（静态服务的精确 HTTPS 来源）、`revision` 和 `signingKeyFile`（临时 RSA PEM 路径）。批准时在 `approvals` 数组写入 `{"pilot":"MKU_01","releaseId":"mku-local-1","version":1}`。含 recipe 的目录默认七天到期。可用 UTC RFC3339 的 `expiresAt` 指定七天内的较早时刻。私钥路径只写在本地配置。由仓库根运行下列命令生成本地候选。

```powershell
node feature/import/tools/upstream-release/release.cjs prepare .codex_tmp/local-release-config.json
node --test feature/import/tools/upstream-release/release.test.cjs
```

新脚本使用已经改编的 `upstream-pilots` 解析器，并附带 [上游 MIT 许可与署名](upstream-release/LICENSE.upstream.txt)。校验通过后，工具先落盘 `scripts/school-directory/releases/<releaseId>/bundle.json` 及 `scripts/school-directory/manifest.json` 审计清单，再签发并原子替换 `scripts/school-directory/upstream-v1.json`。App 从固定官方 HTTPS 静态路径读取 V3 试点的精确 pin。V2 和无 recipe 的旧入口沿用原 registry。

历史静态包留在暂存树中供尚在有效期的目录读取。受控回滚在 `approvals` 中写入 `{"pilot":"MKU_01","reuseReleaseId":"mku-local-1"}` 并提高目录修订。旧 bundle 须已出现在签名审计清单中，且属于同一学校轨道。仅撤回时设置 `"withdrawals":["MKU_01"]` 和更高修订即可清除该入口的路线、recipe 和 pin，脚本及审计清单保持原样。若目录中已无活动 recipe，CLI 默认省略有效期，也接受七天内显式指定的截止时间。

重试时沿用原暂存目录、修订与批准内容。已写入的同一 release ID 仅在 bundle 字节相同时可复用。若持锁进程经核实已经退出，工具把原锁原子移到同一目录的 `.upstream-abandoned-*` 留档后继续。存活、进程状态不明或持有者记录无法验证时保留现有锁。

客户端独立保存 V2 与 V3 缓存，首次缺少 V3 时可补充 APK 的只读上游预览。通过签名、结构和有效期上界校验的 V3 即使已过期，仍可推进修订和撤回旧授权。过期目录保留文件入口和只读资料。冷启先验签比较 V3 主文件、`.new`、`.bak` 等中断文件，再决定高水位。若只能确认较早的证明，先暂停采集并等待更高的签名全量。

CUG 本科两校区默认保留 `PENDING`。`jwgl.cug.edu.cn` 是当前离线夹具契约，正式采集 origin 须用已授权账号取得课表回执后核定，并由主线同步审核 APK 和发行工具中的允许列表。只有 `"fixtureOnly":true` 且静态服务为回环 HTTPS 的测试配置可生成 CUG 候选。客户端须在当前进程通过真实回环 TLS 刷新目录后才能启用 CUG 夹具，脚本也须来自同一 HTTPS 主机和端口。生产入口和冷启只读缓存中的 CUG 夹具均只展示资料。MKU 的公开教务来源是 `https://jwgl.mku.edu.cn`，试点候选状态为 `trial`。真实网页实测和线上签发属于后续授权。 [CUG 统一身份认证](https://wlzx.cug.edu.cn/wlhxxhfw/cyfw1/sfrz.htm) · [CUG 上游入口声明](https://github.com/ShiGuangSchedule/shiguang_warehouse/blob/54f1603e446645b2a6d712be3b5e7d619f27d8ed/resources/CUG/adapters.yaml) · [MKU 教务处通知](https://jwb.mku.edu.cn/info/1047/17409.htm)

验收时可把 `DAWN_UPSTREAM_CATALOG_DRAFT` 指向 A 的同步稿，Node 测试会核对八校与全部附加入口，并输出临时制品目录。将 `DAWN_UPSTREAM_RELEASE_QA` 设为该路径，`SchoolCatalogFeedsTest` 会通过回环 HTTPS 读取实际 CLI 签出的四个目录修订和静态 bundle，覆盖新旧 pin 切换、回滚、撤回和冷启。临时制品只留公钥，测试 PEM 在 CLI 调用后即清除。

CSV 使用 UTF-8，普通 XLSX 读取首个工作表。首行表头可使用 `课程名,星期,开始节,结束节,开始周,结束周,教师,地点,单双周`。支持 `节数` 代替 `结束节`，教师、地点、单双周可省略。WakeUp 支持本地导出和 WakeUp 分享口令，口令路径使用已有 WakeUp 服务。

## OCR 专项

历史 `CYGG/OCR` 的 `a1c0b1b` 包含对比度驱动的预处理分支。可复用的评估对象包括裁剪、缩放和去噪的输入对照，`GridAnalyzer` 的表头、节次锚点和边界框归属，以及 `CourseParser` 的业务字段提取。现有 Android 运行依赖缺少历史识别引擎。识别实验应分开报告三类结果：

- 按合法授权取得的真实截图标注字符与文本框。分开记录无遮挡、模糊压缩、暗色、周末空列、合并节次和叠放两门课等情况。替换姓名、学校、账号及个人标识，并保留原行列结构。
- 对原图及不同预处理分支按相同基线统计字符错误率、关键字段准确率和漏检。识别层用真实图片输入，保留每种来源、分辨率及分母。
- 将人工标注框与识别实际输出分别交给网格归属，报告星期与开始节命中率、漏归属和错归属。课程字段准确率单列，尤其关注历史实现的固定两节、默认周次以及对英文课名做数字替换的逻辑。

用 Kotlin 2.3.20 和 JBR 21 编译历史原版 `GridAnalyzer`，输入周一第 1 节、周四第 2 节和周日第 3 节的三个合成标注框。完整表头与 1–4 节锚点、缺失周末表头两组，星期与节次均命中 3/3。省略第 2 节锚点的一组，星期命中 3/3，节次命中 1/3，周四和周日各错归到上一节。设备 OCR 和真实截图识别率待验证。
