"""严格解析仓库的正式索引与适配登记，收集可回放的 MIT 资产。"""

import posixpath
import re
from pathlib import PurePosixPath

from source_inputs import SyncError, json_bytes, parse_document, require, safe_parts, sha256


ROOT_INDEX = "index/root_index.yaml"
YAML_LIMIT = 256 * 1024
ASSET_LIMIT = 512 * 1024
CATEGORIES = {"GENERAL_TOOL", "BACHELOR_AND_ASSOCIATE", "POSTGRADUATE"}
ADAPTER_KEYS = {"adapter_id", "adapter_name", "category", "asset_js_path", "import_url", "maintainer", "description"}
LICENSE_NAME = re.compile(r"(?:LICEN[CS]E|COPYING)(?:[-_.][A-Za-z0-9_.-]+)?", re.I)
# 两仓当前完整 MIT 权限、保留声明及免责正文的空白归一化摘要。
MIT_BODY_START = "Permission is hereby granted"
MIT_BODY_SHA256 = "fe2a9817987f862eaced948f0468c7f51d2fedfc48c5c505b246a49a3870e9a5"


def fields(row, required, optional=()):
    require(isinstance(row, dict) and required <= row.keys() <= required.union(optional), "对象字段不符合已知格式")


def items(value, limit):
    require(isinstance(value, list) and len(value) <= limit, "列表类型或数量无效")
    return value


def checked_text(value, limit, *, allow_empty=False, multiline=False):
    require(isinstance(value, str) and len(value.encode("utf-16-le")) <= limit * 2 and
            (allow_empty or bool(value.strip())) and
            not any(ord(ch) in range(127, 160) or (ord(ch) < 32 and not (multiline and ch in "\t\n\r")) for ch in value),
            "文本类型、长度或字符无效")
    return value


def code(value):
    require(isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,79}", value), "上游标识无效")
    return value


def child_file(value, extension):
    require(isinstance(value, str), "资源路径应为字符串")
    safe_parts(value)
    require(PurePosixPath(value).suffix.lower() == extension, f"资源需要 {extension} 扩展名")
    return value


def validate_license(data, relative):
    """核对完整 MIT 正文，仅为比较归一化空白，资产仍保留原文。"""
    header, start, body = data.decode("utf-8-sig").partition(MIT_BODY_START)
    notices = [line.strip() for line in header.splitlines() if line.strip()]
    require(len(notices) >= 2 and notices[0] == "MIT License" and
            all(re.fullmatch(r"Copyright \(c\) \S+\s+\S.*", line) for line in notices[1:]),
            f"{relative} 的 MIT 标题或原始版权声明无效")
    normalized = " ".join((start + body).split()).encode("utf-8")
    require(start and sha256(normalized) == MIT_BODY_SHA256, f"{relative} 的 MIT 授权及免责正文不完整或未经确认")


def validate_time_schemes(document):
    """验证轻屿结构化作息，包括完整基线与每种覆盖后的节次顺序。"""
    fields(document, {"version", "sections", "campuses"}, {"note"})
    require(type(document["version"]) is int and document["version"] == 1, "作息版本不受支持")
    if "note" in document:
        checked_text(document["note"], 12000, multiline=True)

    def sections(mapping):
        require(isinstance(mapping, dict) and len(mapping) <= 30, "节次映射类型或数量无效")
        result = {}
        for number, slot in mapping.items():
            require(re.fullmatch(r"[1-9]|[12][0-9]|30", number), "节次编号无效")
            fields(slot, {"startTime", "endTime"})
            start, end = slot["startTime"], slot["endTime"]
            require(all(isinstance(t, str) and re.fullmatch(r"(?:[01][0-9]|2[0-3]):[0-5][0-9]", t)
                        for t in (start, end)) and start < end, "作息时间格式或先后顺序无效")
            result[int(number)] = (start, end)
        return result

    def check_order(table):
        ordered = [table[number] for number in sorted(table)]
        require(all(left[1] <= right[0] for left, right in zip(ordered, ordered[1:])), "作息节次相互重叠")

    baseline = sections(document["sections"])
    require(baseline and set(baseline) == set(range(1, len(baseline) + 1)), "基线节次须连续且完整")
    check_order(baseline)
    seen = set()
    campuses = items(document["campuses"], 40)
    require(campuses, "作息须提供至少一个校区")
    for campus in campuses:
        fields(campus, {"id", "name", "schemes"})
        campus_id = code(campus["id"]).casefold()
        checked_text(campus["name"], 160)
        require(campus_id not in seen, "作息校区 ID 重复")
        seen.add(campus_id)
        names = set()
        keywords = set()
        defaults = 0
        for scheme in items(campus["schemes"], 40):
            fields(scheme, {"name"}, {"keywords", "overrides"})
            name = checked_text(scheme["name"], 160)
            require(name not in names, "同校区作息方案名称重复")
            names.add(name)
            route = items(scheme.get("keywords", []), 60)
            defaults += not route
            for keyword in route:
                fields(keyword, {"pattern"}, {"mode"})
                mode = keyword.get("mode", "prefix")
                require(mode in ("prefix", "contains", "exact"), "作息关键词匹配模式无效")
                key = (mode, checked_text(keyword["pattern"], 100).strip().casefold())
                require(key not in keywords, "同校区作息关键词重复")
                keywords.add(key)
            overrides = sections(scheme.get("overrides", {}))
            require(overrides.keys() <= baseline.keys(), "作息覆盖引用了基线以外的节次")
            check_order(baseline | overrides)
        require(defaults == 1, "每个校区须提供一个默认作息方案")
    return [{"id": campus["id"], "name": campus["name"]} for campus in campuses]


class Warehouse:
    """同一来源的资产与行都绑定到解析前锁定的一个提交。"""

    def __init__(self, source, repository, commit, day, mirror):
        self.info = {"source": source, "repository": repository, "commit": commit, "commitDate": day,
                     "rootIndex": ROOT_INDEX}
        self.mirror = mirror
        self.assets = {}
        self.contents = {}
        self.licenses = {}
        self.schools = {}
        self.rows = {}
        self.total = 0
        self.ignored_tools = 0

    def add(self, relative, kind, data, licenses=()):
        if relative in self.assets:
            require(self.contents[relative] == data and self.assets[relative]["kind"] == kind,
                    "同一资产的内容或类型不一致")
            return
        self.total += len(data)
        require(self.total <= 64 * 1024 * 1024, "单个来源的选中资源超出大小限制")
        self.assets[relative] = self.info | {"relativePath": relative, "sha256": sha256(data),
                                            "bytes": len(data), "kind": kind, "license": "MIT",
                                            "licensePaths": sorted(licenses)}
        self.contents[relative] = data

    def licenses_for(self, relative):
        """记录根、resources/qingyu_only 以及文件所属目录中的许可证。"""
        parents = list(PurePosixPath(relative).parents)
        references = ["LICENSE"]
        for parent in reversed(parents[:-1]):
            folder = str(parent)
            if folder not in self.licenses:
                paths = []
                for name in self.mirror.children(folder):
                    if LICENSE_NAME.fullmatch(name):
                        path = f"{folder}/{name}"
                        data = self.mirror.read(path, 64 * 1024)
                        validate_license(data, path)
                        self.add(path, "license", data, [path])
                        paths.append(path)
                self.licenses[folder] = paths
            references.extend(self.licenses[folder])
        return references

    def load(self):
        license_bytes = self.mirror.read("LICENSE", 64 * 1024)
        validate_license(license_bytes, "LICENSE")
        self.add("LICENSE", "license", license_bytes, ["LICENSE"])
        index_bytes = self.mirror.read(ROOT_INDEX, YAML_LIMIT)
        index = parse_document(index_bytes, ROOT_INDEX, is_yaml=True)
        fields(index, {"schools"})
        self.add(ROOT_INDEX, "root-index", index_bytes, ["LICENSE"])
        folders, school_codes = set(), set()
        for row in items(index["schools"], 1000):
            fields(row, {"id", "name", "initial", "resource_folder"})
            school_id, folder = code(row["id"]), code(row["resource_folder"])
            require(school_id.casefold() not in school_codes and folder.casefold() not in folders,
                    "根索引学校 ID 或资源目录重复")
            school_codes.add(school_id.casefold())
            folders.add(folder.casefold())
            checked_text(row["name"], 160)
            checked_text(row["initial"], 8)
            self.schools[school_id] = row
            self.load_adapters(row, f"resources/{folder}", False)
        require(self.rows, "根索引未发现正式适配器")
        if self.info["source"] == "qingyu":
            by_folder = {row["resource_folder"]: row for row in self.schools.values()}
            for folder in self.mirror.children("qingyu_only"):
                if folder in by_folder:
                    self.load_adapters(by_folder[folder], f"qingyu_only/{folder}", True)
        return self

    def load_adapters(self, school, folder, variant):
        path = f"{folder}/adapters.yaml"
        raw = self.mirror.read(path, YAML_LIMIT, optional=variant)
        if raw is None:
            return
        try:
            document = parse_document(raw, path, is_yaml=True)
            fields(document, {"adapters"})
            rows = items(document["adapters"], 250)
            seen = set()
            included = False
            for row in rows:
                fields(row, ADAPTER_KEYS, {"time_schemes_file", "campus"})
                adapter_id = code(row["adapter_id"])
                require(adapter_id.casefold() not in seen, "同一登记的适配器 ID 重复")
                seen.add(adapter_id.casefold())
                category = row["category"]
                require(isinstance(category, str) and category in CATEGORIES, "适配器类别无效")
                checked_text(row["adapter_name"], 160)
                checked_text(row["import_url"], 2048, allow_empty=True)
                # 轻屿 HAUE 的正式登记可不署个人维护者，原始 MIT 署名仍保留。
                checked_text(row["maintainer"], 240, allow_empty=True)
                checked_text(row["description"], 16000, allow_empty=True, multiline=True)
                script = child_file(row["asset_js_path"], ".js")
                if "campus" in row:
                    checked_text(row["campus"], 160)
                if category == "GENERAL_TOOL":
                    self.ignored_tools += 1
                    continue
                self.load_row(school, folder, variant, path, row, adapter_id, script)
                included = True
            if included:
                self.add(path, "adapter-index", raw, self.licenses_for(path))
        except (ValueError, TypeError) as error:
            reason = str(error) if isinstance(error, SyncError) else "字段编码或类型无效"
            raise SyncError(f"{self.info['source']}/{path}：{reason}") from None

    def load_row(self, school, folder, variant, index_path, row, adapter_id, script):
        script_path = posixpath.join(folder, script)
        data = self.mirror.read(script_path, ASSET_LIMIT, optional=variant)
        if data is None:
            script_path = f"resources/{school['resource_folder']}/{script}"
            data = self.mirror.read(script_path, ASSET_LIMIT)
        require(not data.startswith(b"version https://git-lfs.github.com/spec/"), "脚本是未解析的 Git LFS 指针")
        self.add(script_path, "browser-script-source", data, self.licenses_for(script_path))
        time_path, campuses = None, []
        if "time_schemes_file" in row:
            time_path = f"{folder}/{child_file(row['time_schemes_file'], '.json')}"
            times = self.mirror.read(time_path, ASSET_LIMIT)
            campuses = validate_time_schemes(parse_document(times, time_path, is_yaml=False))
            self.add(time_path, "time-schemes", times, self.licenses_for(time_path))
        row_id = f"{self.info['source']}/{folder}/{adapter_id}"
        self.rows[row_id] = {
            "source": self.info["source"], "upstreamSchoolId": school["id"], "upstreamAdapterId": adapter_id,
            "name": row["adapter_name"], "studentType": row["category"], "campus": row.get("campus"),
            "maintainer": row["maintainer"],
            "indexPath": index_path, "scriptPath": script_path, "scriptSha256": sha256(data),
            "timeSchemesPath": time_path, "timeSchemesSha256": self.assets[time_path]["sha256"] if time_path else None,
            "timeSchemeCampuses": campuses, "metadataSha256": sha256(json_bytes(row)),
            "upstreamVariant": "qingyu_only" if variant else "resources",
        }
        # URL 供内存中的草稿投影。原始地址保留在原始登记里，清单不重复存储查询参数。
        self.rows[row_id]["_importUrl"] = row["import_url"]
