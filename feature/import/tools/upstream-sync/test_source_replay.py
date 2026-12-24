"""以最小本地镜像检查内容锁和引用完整性。"""

import json
import unittest
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from zipfile import ZipFile

from source_inputs import SyncError, json_bytes, resolve_source
from sync import SOURCES, load_warehouses, make_inventory, preview_bytes, replay_identities
from warehouse import ROOT_INDEX, validate_license


MIT_FIXTURE = b"""MIT License

Copyright (c) 2026 Fixture

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
"""


class SourceReplayTest(unittest.TestCase):
    COMMIT = "a" * 40
    DAY = "2026-12-01"
    SCRIPT = "resources/FIXTURE/pilot.js"
    ADAPTERS = "resources/FIXTURE/adapters.yaml"

    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        root = Path(scratch.name).resolve()
        self.directory = root / "mirror"
        self.archive = root / "mirror.zip"
        # JSON 是这个 YAML 加载器支持的子集，方便复用确定性的字节格式。
        self.files = {
            "LICENSE": MIT_FIXTURE,
            ROOT_INDEX: json_bytes({"schools": [
                {"id": "FIXTURE", "name": "示例学校", "initial": "S", "resource_folder": "FIXTURE"},
            ]}),
            self.ADAPTERS: json_bytes({"adapters": [{
                "adapter_id": "FIXTURE_01", "adapter_name": "示例教务",
                "category": "BACHELOR_AND_ASSOCIATE", "asset_js_path": "pilot.js",
                "import_url": "", "maintainer": "", "description": "",
            }]}),
            self.SCRIPT: b"// Synthetic browser asset, stored as bytes.\n",
        }
        for name, data in self.files.items():
            destination = self.directory / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(data)
        self.write_archive(self.files)
        self.spec = SOURCES["shiguang"]
        repository = self.spec["repository"]
        # 只替换网络输入。实际提交解析、归档读取和清单生成沿用生产路径。
        github = {
            f"https://api.github.com/repos/{repository}/commits/main": json_bytes({
                "sha": self.COMMIT, "commit": {"committer": {"date": self.DAY + "T00:00:00Z"}},
            }),
            f"https://codeload.github.com/{repository}/zip/{self.COMMIT}": self.archive.read_bytes(),
        }
        with patch("source_inputs.fetch", side_effect=lambda url, _: github[url]):
            resolved = resolve_source(self.spec, None, None, None)
            self.online = load_warehouses({"shiguang": resolved}, {}, {})
        self.inventory = make_inventory(self.online, {}, [])
        self.replay_locks = replay_identities(self.inventory)

    def write_archive(self, files):
        archive_root = f"shiguang_warehouse-{self.COMMIT}/"
        with ZipFile(self.archive, "w") as archive:
            archive.comment = self.COMMIT.encode("ascii")
            for name, data in files.items():
                archive.writestr(archive_root + name, data)

    def replay(self, mirror, day=None):
        resolved = resolve_source(self.spec, self.COMMIT, mirror, day, self.replay_locks["shiguang"])
        return load_warehouses(
            {"shiguang": resolved}, {"shiguang": mirror}, {}, self.replay_locks,
        )["shiguang"]

    def test_nonbaseline_lock_replays_identical_records_and_bytes(self):
        self.assertNotEqual(self.COMMIT, self.spec["pinnedCommit"])
        online = self.online["shiguang"]
        for mirror in (self.archive, self.directory):
            with self.subTest(mirror=mirror.name):
                replayed = self.replay(mirror)
                self.assertEqual(self.inventory, make_inventory({"shiguang": replayed}, {}, []))
                self.assertEqual(online.rows, replayed.rows)
                self.assertEqual(online.contents, replayed.contents)

    def test_broken_directory_rejects_missing_referenced_script(self):
        (self.directory / self.SCRIPT).unlink()
        with self.assertRaisesRegex(SyncError, "缺少 resources/FIXTURE/pilot[.]js"):
            self.replay(self.directory)

    def test_nonbaseline_lock_rejects_mutated_zip_and_directory_for_same_commit(self):
        changed = b"// Changed fixture.\n"
        (self.directory / self.SCRIPT).write_bytes(changed)
        self.write_archive(self.files | {self.SCRIPT: changed})
        for mirror in (self.archive, self.directory):
            with self.subTest(mirror=mirror.name):
                with self.assertRaisesRegex(SyncError, "所选资产或通用工具计数与重放锁不一致"):
                    self.replay(mirror)

    def test_nonbaseline_local_replay_requires_compatible_authority(self):
        with self.assertRaisesRegex(SyncError, "--replay-lock"):
            resolve_source(self.spec, self.COMMIT, self.directory, self.DAY)
        with self.assertRaisesRegex(SyncError, "本地日期与重放锁不一致"):
            self.replay(self.archive, day="2026-12-02")
        incompatible = deepcopy(self.inventory)
        incompatible["assets"]["shiguang/" + self.SCRIPT]["commit"] = "b" * 40
        with self.assertRaisesRegex(SyncError, "资产身份与重放锁不一致"):
            replay_identities(incompatible)

    def test_zip_members_and_local_references_reject_nonportable_names(self):
        for filename in ("cOn.js", "LpT¹.js", "pilot.js:stream.js", "pilot.js."):
            with self.subTest(filename=filename):
                declaration = self.files[self.ADAPTERS].replace(b"pilot.js", filename.encode("utf-8"))
                (self.directory / self.ADAPTERS).write_bytes(declaration)
                self.write_archive(self.files | {f"resources/FIXTURE/{filename}": b"// Synthetic.\n"})
                for mirror in (self.archive, self.directory):
                    with self.assertRaisesRegex(SyncError, "不安全的相对路径"):
                        self.replay(mirror)


class LicenseTest(unittest.TestCase):
    def test_complete_body_is_required_even_with_all_three_old_keywords(self):
        validate_license(MIT_FIXTURE.replace(b"\n", b"\r\n"), "LICENSE")
        truncated = MIT_FIXTURE.split(b", free of charge", 1)[0]
        with self.assertRaisesRegex(SyncError, "授权及免责正文不完整"):
            validate_license(truncated, "LICENSE")


class PreviewProjectionTest(unittest.TestCase):
    def test_readonly_cards_use_hostname_only_for_display_collisions(self):
        note = "核对上游登记版本，入口与解析均待实测。"
        entry = {"schoolId": "fixture", "name": "教务", "campus": "校本部", "studentType": "本科/专科",
                 "provider": "other", "status": "pending", "entryCheckedOn": "2026-12-13", "supportNote": note}
        draft = {
            "schools": [{"id": "fixture", "name": "示例学校"}],
            "adapters": [
                entry | {"id": "cas", "loginUrl": "https://CAS.example.edu.cn/auth/login"},
                entry | {"id": "cas-alias", "loginUrl": "https://cas.example.edu.cn/alternate"},
                entry | {"id": "jw", "loginUrl": "https://JW.example.edu.cn/student/timetable"},
                entry | {"id": "south", "campus": "南校区", "loginUrl": "https://jw.example.edu.cn/other"},
            ],
        }
        original = deepcopy(draft)
        preview = json.loads(preview_bytes(draft, {"schools": [], "revision": 1}))
        self.assertEqual([row["id"] for row in preview["adapters"]], ["cas", "jw", "south"])
        self.assertEqual([row["supportNote"] for row in preview["adapters"]], [
            f"{note} 登记域名 cas.example.edu.cn", f"{note} 登记域名 jw.example.edu.cn", note,
        ])
        self.assertEqual(draft, original)
