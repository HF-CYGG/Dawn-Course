# 学校上游同步

在仓库根目录运行。工具使用 Node.js、Python 及构建用 PyYAML 6.0.2。

    node feature/import/tools/school-directory.cjs sync --output .codex_tmp/candidate-main
    node feature/import/tools/school-directory.cjs sync --output .codex_tmp/candidate-pinned --shiguang-input .codex_tmp/shiguang.zip --qingyu-input .codex_tmp/qingyu.zip --export-preview
    node feature/import/tools/school-directory.cjs sync --output .codex_tmp/candidate-replay --shiguang-input .codex_tmp/shiguang.zip --qingyu-input .codex_tmp/qingyu --replay-lock .codex_tmp/candidate-main/inventory.json

- 在线默认分别锁定两个仓库的 main。可用 --shiguang-commit 和 --qingyu-commit 指定完整 SHA。
- 每个来源可独立用 GitHub ZIP 或已解包目录重放。本地非基线镜像必须提供 --replay-lock，复用已核实候选的 inventory.json。工具会核对仓库、提交、UTC 日期和全部所选相对路径及内容摘要。基线提交使用内置锁。本地可用 --<来源>-commit 和 --<来源>-date 显式核对期望的提交和日期。
- 生成重放锁时先在线同步。工具从 GitHub 提交 API 确定提交和日期，再读取固定仓库和 SHA 的官方归档。保留生成的 inventory.json 及相应镜像，后续将该清单直接交给 --replay-lock。重放应使用来自该已核实候选的清单。
- `--pinned-output <新目录>` 同时输出已锁定的双仓基线候选。与 `--compare-pinned` 同时使用时，两者复用同一次读取和投影。CI 将它单独缓存，用于回放真实的目录投影与资产摘要。
- 输出路径须为新路径。完成双源读取、去重和 V2 校验后才将整份候选移到该路径。日同步在该 ref 有上次成功清单时用 --previous 比较，缓存未命中时用 --compare-pinned 并记录比较来源。仅候选、回归和产物上传均成功的定时运行更新缓存。手动运行以固定基线比较。本地重放需要离线比较时，可通过 --previous 提供已保存的比较清单。
- --export-preview 要求双源基线和随包人工目录。候选内也含对应预览。V2 的待验证网页入口具备解码所需的 HTTPS 登录字段。客户端合并预览时清除入口授权。

## 签发交接

| 输出 | 用途 |
| --- | --- |
| inventory.json | 提交锁、原始索引学校记录、源适配器记录、V2 ID 对照、资产路径及 SHA-256、MIT 许可路径 |
| assets/&lt;来源&gt;/&lt;相对路径&gt; | 原始 MIT 文件、根索引、正式适配声明及其引用的脚本和作息。浏览器脚本用于查阅或改编 |
| catalog-draft.json | 由 `validate-candidate` 读取的完整未签 V2 草稿，沿用人工基线修订号。来源证据通过清单中的仓库、提交和登记路径定位 |
| report.json | 比较来源、索引及资产和适配记录的新增、变更与撤回，另含实体冲突与待复核入口 |

可按 identities.json 的格式补充人工对照。来源代码和学校名同时匹配时应用已确认的映射。规范学校、身份、校区、教务类型、名称及可用登录地址一致，且脚本和作息摘要均一致的记录共享入口和 `sourceRepositories`。不同脚本或作息保留单独的来源记录和入口。草稿中的 `entryCheckedOn` 记录上游登记的提交日期，实际入口与解析待实测。

## 自动签发和国内分发

日同步在 GitHub 上锁定拾光和轻屿的 `main`，运行候选与离线回放门禁。默认分支的发布任务需要仓库变量 `DAWN_UPSTREAM_PUBLISH_ENABLED=true`，以及 `school-upstream-release` 环境中的 `DAWN_UPSTREAM_SIGNING_KEY`、`DAWN_UPSTREAM_PUBLISH_TOKEN` 和 `DAWN_UPSTREAM_VERIFY_PUBLIC_KEY`。校验公钥必须与正式 APK 的 `SCRIPT_VERIFY_PUBLIC_KEY` 相同，可配置 SPKI PEM 或 Base64 DER。手动指定任一上游提交只能生成候选。

目前两仓的闽南科技学院 MKU 正式登记可自动评估。工具只在仓库、学校、入口、资产和已知脚本结构一致时提取课长和课间两个数字，再通过 Dawn 的固定采集契约和受信模板生成纯解析器。作息回放检查连堂起止、跳周、单双周、重叠课段和作息不一致时的行为。浏览器脚本始终保留为候选资产。两源生成同一制品时保留双方来源。不同制品分别记录，超出 APK 已支持的单一 MKU 入口时，另一来源仍待验证。CUG 仍受现有回环试点限制。其他学校只有在现行客户端具有已确认的采集和解析能力后，才可能进入自动签发。

分发从 `https://yyh163.xyz:10000/scripts/school-directory/` 读取并验证现行签名状态，以现行修订向 `/api/v1/scripts/upstream/publish` 提交 CAS。已有撤回状态持续生效。验证失败保留已签发 pin，活跃来源仅展示本轮验证通过且生成现行制品的仓库，签发出处另存审计。签名目录内容相同时复用现行修订，临近有效期时更新信封。无新制品的观测请求带有现行目录信封、`manifest: null` 和 `bundles: []`。

发布确认后，CI 逐字节核对公众路径上的签名目录与所有现行 bundle，并向 `/api/v1/scripts/upstream/download-check` 回报同一修订的真实结果。`school-upstream-distribution` 产物内的 `distribution.json` 记录源提交、候选摘要、等待原因、已签发修订、下载检查及回报状态。诊断文件仅包含公开的身份、摘要、状态和受控错误码。

离线验收用临时签名密钥、内存服务和回环 HTTP。先按本页开头重放双源锁定镜像，再将候选目录设为 `DAWN_UPSTREAM_TEST_CANDIDATE`。将本轮待验证候选目录设为 `DAWN_UPSTREAM_TEST_LIVE_CANDIDATE` 可同时复核本轮投影和签发。CI 将两项都设为实际流程产物。

    node --test feature/import/tools/upstream-release/*.test.cjs
