"""双源候选生成。现有目录工具负责最终 V2 草稿结构校验。"""

import argparse
import ipaddress
import os
import re
import subprocess
import sys
import tempfile
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path
from urllib.error import URLError
from urllib.parse import urlsplit
from zipfile import BadZipFile

import yaml

from source_inputs import (SyncError, bounded_read, commit_id, directory_path, json_bytes, no_link_stat,
                           offline_source_date, open_mirror, parse_document, require, resolve_source,
                           safe_parts, sha256, utc_day)
from warehouse import ROOT_INDEX, Warehouse, checked_text, fields


SOURCES = {
    "shiguang": {"repository": "ShiGuangSchedule/shiguang_warehouse",
                 "pinnedCommit": "54f1603e446645b2a6d712be3b5e7d619f27d8ed", "pinnedDate": "2026-12-13",
                 "pinnedAssets": "133db65f1605e38e20b5ef8e559e10fb1035b2578ee7e9ad8ebaf00734dc3673",
                 "pinnedIgnoredTools": 8},
    "qingyu": {"repository": "Mutx163/qingyu_warehouse",
               "pinnedCommit": "708cf9f20e568529e6c1c8966efa68e7adca41db", "pinnedDate": "2026-12-08",
               "pinnedAssets": "8ea06de61188b934338202982d53efb0405d7967fc87defa87c69412647f13f6",
               "pinnedIgnoredTools": 8},
}
HERE = Path(__file__).resolve().parent
DIRECTORY = HERE.parents[3] / "app/src/main/assets/school-directory/directory.json"
VALIDATOR = HERE.parent / "school-directory.cjs"
DIRECTORY_LIMIT = 512 * 1024
INVENTORY_LIMIT = 32 * 1024 * 1024
UPSTREAM_PROVIDER = "other"


def args():
    parser = argparse.ArgumentParser(description="同步拾光与轻屿的公开索引、适配器和 MIT 资产")
    for source in SOURCES:
        parser.add_argument(f"--{source}-commit", help="40 位 Git SHA。默认取在线 main、本地清单锁或基线")
        parser.add_argument(f"--{source}-input", type=Path, help="本地 GitHub ZIP 或已解包目录")
        parser.add_argument(f"--{source}-date", help="可选核对本地镜像的 UTC Git 提交日期")
    parser.add_argument("--output", required=True, type=Path, help="本次候选目录，须为新路径")
    parser.add_argument("--baseline", type=Path, default=DIRECTORY, help="可信完整 V2 目录")
    parser.add_argument("--overrides", type=Path, help="附加人工确认的来源/ID 对照")
    parser.add_argument("--replay-lock", type=Path, help="已确认的 inventory.json，非基线本地镜像必须提供")
    compare = parser.add_mutually_exclusive_group()
    compare.add_argument("--previous", type=Path, help="上一候选的 inventory.json")
    compare.add_argument("--compare-pinned", action="store_true", help="用两仓基线提交重放作为报告的比较点")
    parser.add_argument("--pinned-output", type=Path, help="额外输出两仓锁定基线候选，供真实资产离线回放")
    parser.add_argument("--export-preview", action="store_true", help="锁定双源基线回放后导出随包学校增量预览")
    return parser.parse_args()


def local_json(path, limit):
    with path.open("rb") as stream:
        return parse_document(bounded_read(stream, limit, path.name), path.name, is_yaml=False)


def replay_identities(inventory):
    """从已确认清单中取出每个来源的提交和全部所选相对路径摘要。"""
    require(isinstance(inventory, dict) and type(inventory.get("version")) is int and inventory["version"] == 1,
            "重放锁清单版本无效")
    sources, assets, ignored = (inventory.get(field) for field in ("sources", "assets", "ignoredGeneralToolRows"))
    require(isinstance(sources, dict) and sources and sources.keys() <= SOURCES.keys() and
            isinstance(assets, dict) and isinstance(ignored, dict) and ignored.keys() == sources.keys(),
            "重放锁缺少有效的来源、资产或通用工具计数")
    identities = {}
    for source, info in sources.items():
        require(isinstance(info, dict) and info.get("source") == source and
                info.get("repository") == SOURCES[source]["repository"],
                f"{source} 的重放锁仓库不一致")
        require(type(ignored[source]) is int and ignored[source] >= 0, f"{source} 的通用工具计数无效")
        identities[source] = {
            "repository": info["repository"], "commit": commit_id(info.get("commit")),
            "commitDate": utc_day(info.get("commitDate")), "assets": {}, "ignoredTools": ignored[source],
        }
    for key, asset in assets.items():
        require(isinstance(asset, dict) and isinstance(asset.get("source"), str) and asset["source"] in identities
                and isinstance(asset.get("relativePath"), str) and isinstance(asset.get("sha256"), str),
                "重放锁的资产记录无效")
        source, relative, digest = asset["source"], asset["relativePath"], asset["sha256"]
        safe_parts(relative)
        identity = identities[source]
        require(key == f"{source}/{relative}" and re.fullmatch(r"[0-9a-f]{64}", digest) and
                all(asset.get(field) == identity[field] for field in ("repository", "commit", "commitDate")),
                f"{source} 的资产身份与重放锁不一致")
        identity["assets"][relative] = digest
    for source, identity in identities.items():
        paths = identity["assets"]
        require({ROOT_INDEX, "LICENSE"} <= paths.keys() and len({path.casefold() for path in paths}) == len(paths),
                f"{source} 的重放锁缺少根索引或许可，或存在路径碰撞")
    return identities


def identity_name(name):
    # 只统一字形、空白和大小写，不作子串、校名后缀或地名推断。
    return " ".join(unicodedata.normalize("NFKC", name).split()).casefold()


def override_table(extra, known_ids):
    table = local_json(HERE / "identities.json", 64 * 1024)
    if extra:
        additions = local_json(extra, 64 * 1024)
        require(isinstance(additions, dict), "人工对照须为对象")
        table.update(additions)
    for key, row in table.items():
        require(re.fullmatch(r"(?:shiguang|qingyu|\*)/[A-Za-z0-9][A-Za-z0-9_-]{0,79}", key),
                "人工对照键须为 source/upstreamSchoolId")
        fields(row, {"schoolName", "schoolId"}, {"campus"})
        checked_text(row["schoolName"], 160)
        require(row["schoolId"] in known_ids, "人工对照须指向可信基线学校 ID")
        if "campus" in row:
            checked_text(row["campus"], 160)
    return table


def resolve_identities(warehouses, baseline, overrides):
    """先识别人工校验的实体，再匹配两个来源一致的学校 ID 与名称。"""
    resolved, conflicts = {}, []
    trusted_names = defaultdict(list)
    code_names, name_codes = defaultdict(set), defaultdict(set)
    for row in baseline["schools"]:
        trusted_names[identity_name(row["name"])].append(row["id"])
    active = {key: {row["upstreamSchoolId"] for row in warehouse.rows.values()}
              for key, warehouse in warehouses.items()}
    for source, warehouse in warehouses.items():
        for upstream_id in active[source]:
            name = identity_name(warehouse.schools[upstream_id]["name"])
            code_names[upstream_id.casefold()].add(name)
            name_codes[name].add(upstream_id.casefold())
    for source, warehouse in warehouses.items():
        for upstream_id in sorted(active[source]):
            row = warehouse.schools[upstream_id]
            key = f"{source}/{upstream_id}"
            name, ident = identity_name(row["name"]), upstream_id.casefold()
            trusted = trusted_names[name]
            override = overrides.get(key, overrides.get(f"*/{upstream_id}"))
            scope = {"schoolId": f"upstream-{ident}" if len(ident) <= 71 else stable_id("upstream", ident.encode("utf-8")),
                     "campus": None}
            reason = None
            if override:
                if name != identity_name(override["schoolName"]):
                    reason = "override-name-mismatch"
                else:
                    scope = {"schoolId": override["schoolId"], "campus": override.get("campus")}
            elif len(trusted) == 1:
                scope["schoolId"] = trusted[0]
            elif len(trusted) > 1:
                reason = "multiple-trusted-school-matches"
            elif len(name_codes[name]) > 1:
                reason = "same-name-different-upstream-id"
            elif len(code_names[ident]) > 1:
                reason = "same-upstream-id-different-name"
            if reason:
                keep_shiguang = reason == "same-upstream-id-different-name" and source == "shiguang"
                conflicts.append({"ref": key, "name": row["name"], "reason": reason,
                                  "decision": "shiguang-baseline" if keep_shiguang else "hold"})
                if not keep_shiguang:
                    continue
            resolved[key] = scope
    return resolved, conflicts


def stable_id(prefix, key):
    return f"{prefix}-{sha256(key)[:24]}"


def project_url(value):
    """投影到 Node 与 Android 共同接受的 URL 子集。查询、片段、端口留给人工复核。"""
    try:
        uri = urlsplit(value)
    except ValueError:
        return None, "entry-url-review"
    if (uri.scheme != "https" or not uri.hostname or uri.netloc.lower() != uri.hostname or "?" in value
            or "#" in value or not value.isascii() or not re.fullmatch(r"[A-Za-z0-9._~:/%+!$&'()*+,;=@-]+", value)
            or re.search(r"%(?![0-9A-Fa-f]{2})|%(?:0[0-9a-f]|1[0-9a-f]|25|2e|2f|5c|7f)", value, re.I)
            or "//" in uri.path or "." in uri.path.split("/") or ".." in uri.path.split("/")):
        return None, "entry-url-review"
    host = uri.hostname
    dns = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
    if len(host) > 253 or not re.fullmatch(rf"{dns}(?:\.{dns})+", host):
        return None, "entry-url-review"
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        # 拒绝浏览器可能归一化为 IP 的数字尾标签以及本地名称。
        if re.fullmatch(r"(?:[0-9]+|0x[0-9a-f]*)", host.rsplit(".", 1)[-1]) or host.endswith((".local", ".localhost")):
            return None, "entry-url-review"
    else:
        if not address.is_global:
            return None, "entry-url-review"
    origin = f"https://{host}"
    return (origin + (uri.path or "/"), origin), None


def candidate_groups(warehouses, resolved):
    """以来源内容指纹切分适配变体，相同内容保留全部出处。"""
    groups = {}
    rows = {}
    evidence = {}
    for source in sorted(warehouses, key=lambda source: (source != "shiguang", source)):
        warehouse = warehouses[source]
        ordered = sorted(warehouse.rows.items(), key=lambda item: (item[1]["upstreamVariant"] != "resources", item[0]))
        for key, raw_row in ordered:
            row = {k: v for k, v in raw_row.items() if k != "_importUrl"}
            rows[key] = row
            school = warehouse.schools[row["upstreamSchoolId"]]
            scope = resolved.get(f"{source}/{school['id']}")
            endpoint, issue = project_url(raw_row["_importUrl"])
            row["entryDisposition"] = issue or "pending"
            if not scope:
                row["entryDisposition"] = "identity-conflict"
                continue
            campus = row["campus"] or scope["campus"]
            token = (scope["schoolId"], row["studentType"], identity_name(campus or "未注明"),
                     UPSTREAM_PROVIDER, identity_name(row["name"]), endpoint[0] if endpoint else None)
            group = groups.setdefault(token, {})
            fingerprint = (row["scriptSha256"], row["timeSchemesSha256"])
            content_group = group.setdefault(fingerprint, [])
            row["candidateRole"] = ("co-provenance" if content_group else
                                    "primary" if len(group) == 1 else "variant-review")
            content_group.append(key)
            evidence[key] = (scope["schoolId"], school, campus, endpoint, warehouse.info)
    return groups, rows, evidence


def project_catalog(warehouses, baseline, overrides):
    resolved, conflicts = resolve_identities(warehouses, baseline, overrides)
    groups, rows, evidence = candidate_groups(warehouses, resolved)
    schools = {row["id"]: row for row in baseline["schools"]}
    adapters = {row["id"]: row for row in baseline["adapters"]}
    base_by_school = defaultdict(list)
    claimed = set()
    for row in baseline["adapters"]:
        base_by_school[row["schoolId"]].append(row)
    grouped = ((token, index, group) for token, variants in groups.items()
               for index, group in enumerate(variants.values()))
    for token, variant, group in grouped:
        key = group[0]
        row = rows[key]
        school_id, school, campus, endpoint, upstream = evidence[key]
        student = "postgraduate" if row["studentType"] == "POSTGRADUATE" else "undergraduate"
        matched = sorted(item["id"] for item in base_by_school[school_id] if item["id"] not in claimed
                         and endpoint and item["mode"] == "web" and item.get("loginUrl") == endpoint[0]
                         and item["studentType"] == student
                         and (campus is None or identity_name(campus) == identity_name(item.get("campus") or "")))
        if matched:
            claimed.update(matched)
            for ref in group:
                rows[ref].update({"schoolId": school_id, "catalogAdapterIds": matched,
                                  "entryDisposition": "trusted-baseline"})
            continue
        # 保留已有主入口 ID。不同实现使用来源记录生成的稳定 ID，脚本更新不会额外创建入口。
        adapter_id = stable_id("upstream-entry", json_bytes(token if variant == 0 else (*token, key)))
        require(adapter_id not in adapters, "生成适配器 ID 与已有目录碰撞")
        schools.setdefault(school_id, {"id": school_id, "name": school["name"],
                                       "aliases": [school["id"]]})
        adapter = {
            "id": adapter_id, "schoolId": school_id, "name": row["name"], "campus": campus or "未注明",
            "studentType": "本科/专科" if student == "undergraduate" else student,
            "provider": UPSTREAM_PROVIDER, "mode": "web",
            "status": "pending" if endpoint else "unavailable",
            # 公开证据由清单中的仓库、提交和 indexPath 精确定位。
            "entryCheckedOn": upstream["commitDate"],
            "sourceRepository": upstream["repository"], "sourceRevision": upstream["commit"],
        }
        repositories = list(dict.fromkeys(evidence[ref][-1]["repository"] for ref in group))
        if len(repositories) > 1:
            adapter["sourceRepositories"] = repositories
        maintainer = row["maintainer"].strip()
        if maintainer and len(maintainer.encode("utf-16-le")) <= 320:
            adapter["sourceMaintainer"] = maintainer
        if endpoint:
            adapter["loginUrl"], origin = endpoint
            adapter["loginOrigins"] = [origin]
        adapters[adapter_id] = adapter
        for ref in group:
            rows[ref].update({"schoolId": school_id, "catalogAdapterIds": [adapter_id]})
    draft = {"version": 2, "revision": baseline["revision"],
             "schools": list(schools.values()), "adapters": list(adapters.values())}
    return draft, rows, conflicts


def make_inventory(warehouses, rows, conflicts):
    return {
        "version": 1, "sources": {key: warehouse.info for key, warehouse in warehouses.items()},
        "indexes": {key: warehouse.schools for key, warehouse in warehouses.items()},
        "ignoredGeneralToolRows": {key: warehouse.ignored_tools for key, warehouse in warehouses.items()},
        "assets": {f"{key}/{path}": asset for key, warehouse in warehouses.items()
                   for path, asset in warehouse.assets.items()},
        "adapters": rows, "conflicts": conflicts,
    }


def change_set(before, after, equivalent):
    return {
        "added": sorted(after.keys() - before.keys()),
        "withdrawn": sorted(before.keys() - after.keys()),
        "changed": sorted(key for key in before.keys() & after.keys() if not equivalent(before[key], after[key])),
    }


def report(previous, current, baseline, draft, *, compare_pinned=False):
    before = previous or {"assets": {}, "adapters": {}, "indexes": {}, "sources": {}}
    school_ids = {school["id"] for school in baseline["schools"]}
    old_indexes = {f"{key}/{school}": row for key, values in before["indexes"].items() for school, row in values.items()}
    new_indexes = {f"{key}/{school}": row for key, values in current["indexes"].items() for school, row in values.items()}
    adapter_changes = change_set(before["adapters"], current["adapters"], lambda left, right: left == right)
    return {
        "baselineRevision": baseline["revision"],
        "comparisonBasis": "pinned-baseline" if compare_pinned else ("previous-inventory" if previous else "none"),
        "comparedSources": {key: value["commit"] for key, value in before["sources"].items()},
        "sourceIndexes": change_set(old_indexes, new_indexes, lambda left, right: left == right),
        "assets": change_set(before["assets"], current["assets"], lambda left, right: left["sha256"] == right["sha256"]),
        "adapters": adapter_changes,
        "proposedSchools": sorted(school["id"] for school in draft["schools"] if school["id"] not in school_ids),
        "regressions": {
            "identityConflicts": current["conflicts"],
            "withdrawnSourceAdapters": adapter_changes["withdrawn"],
            "entryNeedsReview": sorted(key for key, row in current["adapters"].items()
                                       if row["entryDisposition"] == "entry-url-review"),
            "sourceVariantsNeedingReview": sorted(key for key, row in current["adapters"].items()
                                                 if row.get("candidateRole") == "variant-review"),
            "newlyNeedsEntryReview": sorted(key for key, row in current["adapters"].items()
                                           if row["entryDisposition"] == "entry-url-review" and
                                           before["adapters"].get(key, {}).get("entryDisposition") == "pending"),
        },
    }


def load_warehouses(locks, mirrors, cache, replay_locks=None):
    warehouses = {}
    for source, (commit, day) in locks.items():
        spec = SOURCES[source]
        mirror = mirrors.get(source)
        replay = (replay_locks or {}).get(source)
        if mirror is not None:
            require(day == offline_source_date(spec, commit, replay), f"{source} 的提交日期与重放锁不一致")
        if mirror is not None or (source, commit) not in cache:
            with open_mirror(spec, commit, mirror) as reader:
                warehouse = Warehouse(source, spec["repository"], commit, day, reader).load()
            selected = {path: asset["sha256"] for path, asset in warehouse.assets.items()}
            if commit == spec["pinnedCommit"]:
                require(day == spec["pinnedDate"] and sha256(json_bytes(selected)) == spec["pinnedAssets"] and
                        warehouse.ignored_tools == spec["pinnedIgnoredTools"],
                        f"{source} 的基线资源与精确提交清单摘要不一致")
            elif mirror is not None:
                require(selected == replay["assets"] and warehouse.ignored_tools == replay["ignoredTools"],
                        f"{source} 的所选资产或通用工具计数与重放锁不一致")
            cache[source, commit] = warehouse
        warehouses[source] = cache[source, commit]
    return warehouses


def validate_draft(path, *, candidate=False):
    validator = os.environ.get("DAWN_UPSTREAM_NODE", "node")
    command = "validate-candidate" if candidate else "validate"
    require(subprocess.run([validator, str(VALIDATOR), command, str(path)], check=False).returncode == 0,
            "现有 V2 目录校验未通过")


def preview_bytes(draft, baseline):
    """仅导出新增学校。预览不附带任何用于解析、捕获或执行的许可。"""
    trusted = {row["id"] for row in baseline["schools"]}
    schools = [row for row in draft["schools"] if row["id"] not in trusted]
    excluded = {"captureOrigins", "capturePathPrefixes", "sourceRepository", "sourceRevision", "sourceMaintainer",
                "sourceRepositories"}
    adapters = [{key: value for key, value in row.items() if key not in excluded}
                for row in draft["adapters"] if row["schoolId"] not in trusted]
    require(schools and adapters and all(row["status"] in ("pending", "unavailable") and
            not {"scriptKey", "scriptSchoolId", "releaseId", "sha256"} & row.keys() for row in adapters),
            "预览只能包含新增学校及待验证或不可用入口")
    # 客户端合并时清除登录地址，只用仍可见的字段识别重名卡片。
    visible_fields = ("schoolId", "name", "campus", "studentType", "provider", "status", "entryCheckedOn", "supportNote")
    keys = [tuple(row.get(field) for field in visible_fields) for row in adapters]
    counts = Counter(keys)
    shown = set()
    display_rows = []
    for row, key in zip(adapters, keys):
        if counts[key] > 1:
            endpoint, _ = project_url(row.get("loginUrl") or "")
            hostname = endpoint[1].removeprefix("https://") if endpoint else None
            display_key = (key, hostname)
            # 相同域名下无法用只读信息区分的变体共享一张卡片。
            if display_key in shown:
                continue
            shown.add(display_key)
            if hostname:
                label = f"登记域名 {hostname}"
                note = row.get("supportNote")
                row["supportNote"] = f"{note} {label}" if note else label
        display_rows.append(row)
    payload = json_bytes({"version": 2, "revision": baseline["revision"], "schools": schools, "adapters": display_rows})
    require(len(payload) <= DIRECTORY_LIMIT, "随包预览超过 Android 目录上限")
    return payload


def publish(output, warehouses, inventory, draft, changes, preview=None):
    output = output.absolute()
    require(not os.path.lexists(output), "候选目录已存在，请使用新目录以保留上一候选")
    parent = directory_path(output.parent)
    with tempfile.TemporaryDirectory(prefix=".school-upstream-", dir=parent) as scratch:
        staged = Path(scratch) / "candidate"
        staged.mkdir()
        for source, warehouse in warehouses.items():
            for relative, data in warehouse.contents.items():
                path = staged / "assets" / source / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
        (staged / "inventory.json").write_bytes(json_bytes(inventory))
        (staged / "catalog-draft.json").write_bytes(json_bytes(draft))
        (staged / "report.json").write_bytes(json_bytes(changes))
        validate_draft(staged / "catalog-draft.json", candidate=True)
        if preview is not None:
            (staged / "upstream-preview.json").write_bytes(preview)
        require(not os.path.lexists(output), "候选输出已被其他运行使用")
        staged.rename(output)
    if preview is not None:
        target = DIRECTORY.with_name("upstream-preview.json")
        directory_path(target.parent)
        if os.path.lexists(target):
            no_link_stat(target)
        with tempfile.TemporaryDirectory(prefix=".upstream-preview-", dir=target.parent) as scratch:
            temporary = Path(scratch) / target.name
            temporary.write_bytes(preview)
            temporary.replace(target)


def main(options):
    require(yaml.__version__ == "6.0.2", "构建工具需要 PyYAML 6.0.2")
    validate_draft(options.baseline)
    baseline = local_json(options.baseline, DIRECTORY_LIMIT)
    require(baseline["version"] == 2 and "baseRevision" not in baseline, "基线须为完整 V2 目录")
    overrides = override_table(options.overrides, {row["id"] for row in baseline["schools"]})
    mirrors = {source: getattr(options, f"{source}_input") for source in SOURCES}
    replay = replay_identities(local_json(options.replay_lock, INVENTORY_LIMIT)) if options.replay_lock else {}
    pinned = {source: (spec["pinnedCommit"], spec["pinnedDate"]) for source, spec in SOURCES.items()}
    locks = {source: resolve_source(spec, getattr(options, f"{source}_commit"), mirrors[source],
                                    getattr(options, f"{source}_date"), replay.get(source))
             for source, spec in SOURCES.items()}
    require(not options.export_preview or (locks == pinned and options.baseline.resolve() == DIRECTORY),
            "随包预览要求双源基线提交和随包人工目录")
    cache = {}
    warehouses = load_warehouses(locks, mirrors, cache, replay)
    draft, rows, conflicts = project_catalog(warehouses, baseline, overrides)
    inventory = make_inventory(warehouses, rows, conflicts)
    previous = None
    if options.previous:
        previous = local_json(options.previous, INVENTORY_LIMIT)
        require(previous["version"] == 1, "上一次候选清单版本无效")
    if options.compare_pinned or options.pinned_output:
        # 比较和回放共享同一次双源归档读取，不重复请求锁定提交。
        old = load_warehouses(pinned, {}, cache)
        old_draft, old_rows, old_conflicts = project_catalog(old, baseline, overrides)
        old_inventory = make_inventory(old, old_rows, old_conflicts)
        if options.compare_pinned:
            previous = old_inventory
        if options.pinned_output:
            old_changes = report(None, old_inventory, baseline, old_draft)
            publish(options.pinned_output, old, old_inventory, old_draft, old_changes)
    preview = preview_bytes(draft, baseline) if options.export_preview else None
    changes = report(previous, inventory, baseline, draft, compare_pinned=options.compare_pinned)
    publish(options.output, warehouses, inventory, draft, changes, preview)
    print(f"双源草稿完成：{len(draft['schools'])} 所学校、{len(draft['adapters'])} 条入口，"
          f"{len(inventory['assets'])} 份资产，{len(conflicts)} 条身份冲突")


if __name__ == "__main__":
    try:
        main(args())
    except SyncError as error:
        print(f"同步失败：{error}", file=sys.stderr)
        sys.exit(1)
    except (BadZipFile, KeyError, TypeError, ValueError, OSError, URLError) as error:
        # 路径、响应头和正文均可能携带本机或上游敏感值。
        print(f"同步失败：{type(error).__name__}，请核对提交、网络和输入文件", file=sys.stderr)
        sys.exit(1)
