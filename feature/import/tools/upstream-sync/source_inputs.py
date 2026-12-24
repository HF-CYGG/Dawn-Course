"""读取精确提交的镜像。上游文件只作为有界字节和结构化数据访问。"""

import hashlib
import json
import re
import stat
import tempfile
import unicodedata
from contextlib import contextmanager
from datetime import date
from pathlib import Path
from urllib.request import HTTPRedirectHandler, Request, build_opener
from zipfile import ZipFile

import yaml


MAX_MIRROR_ENTRIES = 12_000
MAX_MIRROR_BYTES = 96 * 1024 * 1024
DOS_DEVICE_STEM = re.compile(r"(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[1-9¹²³])", re.I | re.ASCII)


class SyncError(ValueError):
    """可以安全显示的同步错误。避免输出上游文件正文。"""


def require(condition, message):
    if not condition:
        raise SyncError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def json_bytes(value):
    # 各平台统一 UTF-8、键顺序和行尾。紧凑票据也可供现有目录工具读取。
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")


def unique_mapping(pairs):
    result = {}
    for key, value in pairs:
        require(isinstance(key, str) and key not in result, "发现重复键或非字符串键")
        result[key] = value
    return result


class StrictLoader(yaml.SafeLoader):
    """SafeLoader 额外拒绝别名、锚点、重复键和过深的文档。"""

    depth = 0
    nodes = 0

    def compose_node(self, parent, index):
        event = self.peek_event()
        require(not getattr(event, "anchor", None), "YAML 不允许锚点或别名")
        self.depth += 1
        self.nodes += 1
        require(self.depth <= 16 and self.nodes <= 30000, "YAML 结构超限")
        try:
            return super().compose_node(parent, index)
        finally:
            self.depth -= 1

    def construct_mapping(self, node, deep=False):
        return unique_mapping(self.construct_pairs(node, deep))


def parse_document(data, label, *, is_yaml):
    """正文和异常行内容不进入日志。"""
    try:
        source = data.decode("utf-8-sig" if is_yaml else "utf-8")
        if is_yaml:
            return yaml.load(source, Loader=StrictLoader)
        return json.loads(source, object_pairs_hook=unique_mapping, parse_constant=reject_constant)
    except (UnicodeError, yaml.YAMLError, ValueError, RecursionError) as error:
        mark = getattr(error, "problem_mark", None)
        position = f"（第 {mark.line + 1} 行）" if mark else ""
        reason = f"：{error}" if isinstance(error, SyncError) else ""
        raise SyncError(f"{label} 的结构无效{position}{reason}") from None


def reject_constant(_):
    raise SyncError("JSON 不允许非有限数字")


def safe_parts(relative):
    """归档路径可跨平台重放。拒绝歧义路径、设备名和备用数据流。"""
    parts = relative.split("/")
    require(all(
        part and part not in (".", "..") and not part.endswith((" ", "."))
        and not re.search(r'[\\:*?"<>|\x00-\x1f\x7f]', part)
        and not DOS_DEVICE_STEM.fullmatch(part.split(".", 1)[0].rstrip(" "))
        and unicodedata.normalize("NFC", part) == part
        for part in parts
    ), "发现不安全的相对路径")
    return parts


def no_link_stat(path):
    metadata = path.lstat()
    require(not stat.S_ISLNK(metadata.st_mode) and
            not (getattr(metadata, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT),
            "发现符号链接或 Windows 重解析点")
    return metadata


def directory_path(path):
    """沿绝对路径逐段验证目录，防止镜像根或其祖先重定向。"""
    absolute = path.absolute()
    for part in [*reversed(absolute.parents), absolute]:
        require(part.name not in (".", "..") and stat.S_ISDIR(no_link_stat(part).st_mode), "需要普通目录")
    return absolute


def bounded_read(stream, limit, label):
    data = stream.read(limit + 1)
    require(0 < len(data) <= limit, f"{label} 为空或超出大小限制")
    return data


class Directory:
    """用与 ZIP 一致的路径规则盘点解包镜像，文件正文仍按索引读取。"""

    def __init__(self, root):
        self.root = directory_path(root)
        self.members = set()
        folded = set()
        pending = [self.root]
        total = 0
        while pending:
            for child in pending.pop().iterdir():
                safe_parts(child.name)
                relative = child.relative_to(self.root).as_posix()
                require(relative.casefold() not in folded, "目录路径重复或大小写碰撞")
                folded.add(relative.casefold())
                self.members.add(relative)
                metadata = no_link_stat(child)
                if stat.S_ISDIR(metadata.st_mode):
                    pending.append(child)
                else:
                    require(stat.S_ISREG(metadata.st_mode), "镜像目录含特殊条目")
                    total += metadata.st_size
                require(len(self.members) < MAX_MIRROR_ENTRIES and total <= MAX_MIRROR_BYTES,
                        "镜像目录条目数或大小超限")

    def find(self, relative, is_dir=False):
        current = self.root
        parts = safe_parts(relative)
        if relative not in self.members:
            return None
        for index, part in enumerate(parts):
            current = current / part
            try:
                mode = no_link_stat(current).st_mode
            except FileNotFoundError:
                return None
            is_leaf = index == len(parts) - 1
            require((stat.S_ISDIR if is_dir or not is_leaf else stat.S_ISREG)(mode),
                    f"{relative} 的文件类型无效")
        return current

    def children(self, relative):
        path = self.find(relative, is_dir=True)
        return sorted(child.name for child in path.iterdir()) if path is not None else []

    def read(self, relative, limit, optional=False):
        path = self.find(relative)
        if path is None and optional:
            return None
        require(path is not None, f"缺少 {relative}")
        with path.open("rb") as stream:
            return bounded_read(stream, limit, relative)


class Archive:
    """索引 GitHub ZIP 成员，绝不把归档按路径解包。"""

    def __init__(self, archive, repository, commit):
        root = f"{repository.split('/')[1]}-{commit}"
        self.archive = archive
        require(archive.comment == commit.encode("ascii"), "归档的 Git 提交注释与锁定值不一致")
        seen = set()
        self.files = {}
        self.directories = {}
        entries = archive.infolist()
        require(0 < len(entries) <= MAX_MIRROR_ENTRIES and sum(item.file_size for item in entries) <= MAX_MIRROR_BYTES,
                "归档条目数或展开大小超限")
        for entry in entries:
            parts = safe_parts(entry.orig_filename.removesuffix("/"))
            require(parts[0] == root, "归档根与锁定仓库及提交不一致")
            kind = stat.S_IFMT(entry.external_attr >> 16)
            expected_kind = stat.S_IFDIR if entry.is_dir() else stat.S_IFREG
            require(kind in (0, expected_kind) and not (entry.flag_bits & 1), "归档含链接、特殊或加密条目")
            relative = "/".join(parts[1:])
            folded = relative.casefold()
            require(folded not in seen and (relative or entry.is_dir()), "归档路径重复或碰撞")
            seen.add(folded)
            if entry.is_dir():
                self.directories.setdefault(relative, set())
            else:
                self.files[relative] = entry
            # GitHub 归档有显式目录。也允许只声明文件与隐式父目录。
            for depth in range(1, len(parts)):
                parent = "/".join(parts[1:depth])
                self.directories.setdefault(parent, set()).add(parts[depth])
        all_folders = self.directories.keys()
        require(not any(path in self.files for path in all_folders), "归档的文件与目录路径发生冲突")
        require(len({path.casefold() for path in all_folders}) == len(all_folders) and
                not ({path.casefold() for path in all_folders} & {path.casefold() for path in self.files}),
                "归档的隐式目录路径发生大小写冲突")

    def children(self, relative):
        return sorted(self.directories.get(relative, ()))

    def read(self, relative, limit, optional=False):
        safe_parts(relative)
        entry = self.files.get(relative)
        if entry is None and optional:
            return None
        require(entry is not None and entry.file_size <= limit, f"缺少 {relative} 或文件大小超限")
        with self.archive.open(entry) as stream:
            return bounded_read(stream, limit, relative)


class NoRedirect(HTTPRedirectHandler):
    """公开归档和 GitHub API 使用固定主机与固定 API 路径。"""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch(url, limit):
    request = Request(url, headers={"User-Agent": "Dawn-Course-School-Upstream-Sync"})
    with build_opener(NoRedirect).open(request, timeout=30) as response:
        return bounded_read(response, limit, "GitHub 响应")


def commit_id(value):
    require(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}", value), "提交须为 40 位小写 Git SHA")
    return value


def utc_day(value):
    require(isinstance(value, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", value), "需要 UTC 提交日期 YYYY-MM-DD")
    return date.fromisoformat(value).isoformat()


def offline_source_date(spec, commit, replay):
    """本地 Git SHA 是定位信息，提交日期和资产身份由可信锁确立。"""
    if commit == spec["pinnedCommit"]:
        return spec["pinnedDate"]
    require(replay is not None, "本地非基线镜像需通过 --replay-lock 提供已确认的 inventory.json")
    require(replay["repository"] == spec["repository"] and replay["commit"] == commit,
            "本地仓库或提交与重放锁不一致")
    return replay["commitDate"]


def resolve_source(spec, requested_commit, mirror, mirror_date, replay=None):
    """先一次性解析 main，随后两个仓库所有读取均使用各自锁定的提交。"""
    if requested_commit is not None:
        commit_id(requested_commit)
    if mirror is not None:
        commit = requested_commit or (replay["commit"] if replay else spec["pinnedCommit"])
        day = offline_source_date(spec, commit, replay)
        require(mirror_date is None or utc_day(mirror_date) == day, "本地日期与重放锁不一致")
        return commit, day
    require(mirror_date is None, "本地提交日期须与本地镜像一起使用")
    if requested_commit == spec["pinnedCommit"]:
        return requested_commit, spec["pinnedDate"]
    ref = requested_commit or "main"
    document = parse_document(fetch(f"https://api.github.com/repos/{spec['repository']}/commits/{ref}", 1024 * 1024),
                              "GitHub 提交响应", is_yaml=False)
    commit = commit_id(document["sha"])
    require(requested_commit in (None, commit), "GitHub 响应提交与请求不一致")
    timestamp = document["commit"]["committer"]["date"]
    require(isinstance(timestamp, str) and timestamp.endswith("Z"), "GitHub 提交时间须为 UTC")
    return commit, utc_day(timestamp[:10])


@contextmanager
def open_mirror(spec, commit, mirror):
    """支持本地 GitHub ZIP 和目录。远程 ZIP 仅写入私有临时文件。"""
    limit = 32 * 1024 * 1024
    if mirror is not None:
        directory_path(mirror.absolute().parent)
        file_info = no_link_stat(mirror)
        if stat.S_ISDIR(file_info.st_mode):
            yield Directory(mirror)
            return
        require(stat.S_ISREG(file_info.st_mode) and 0 < file_info.st_size <= limit, "本地归档类型或大小无效")
        with ZipFile(mirror) as archive:
            yield Archive(archive, spec["repository"], commit)
        return
    with tempfile.TemporaryFile() as archive_file:
        data = fetch(f"https://codeload.github.com/{spec['repository']}/zip/{commit}", limit)
        archive_file.write(data)
        archive_file.seek(0)
        with ZipFile(archive_file) as archive:
            yield Archive(archive, spec["repository"], commit)
