#!/usr/bin/env python3
"""Cases for scripts/gen-notices.py, on a small Gradle cache made for each case (stdlib only, offline).

    python3 -I scripts/ci/gen-notices.test.py
"""

from __future__ import annotations

import importlib.util
import io
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("gen_notices", HERE.parent / "gen-notices.py")
gn = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gn)

MIT_BODY = (
    "Permission is hereby granted, free  of charge, to any person obtaining\n"
    "a  copy  of this  software  and  associated  documentation files  (the\n"
    "\"Software\"), to deal in the Software without restriction.\n\n"
    "THE  SOFTWARE IS  PROVIDED  \"AS  IS\", WITHOUT WARRANTY OF ANY KIND.\n"
)


def pom(group: str, name: str, version: str, licences: list[tuple[str, str]] = (), extra: str = "", packaging: str = "") -> str:
    lic = "".join(f"<license><name>{n}</name><url>{u}</url></license>" for n, u in licences)
    lic = f"<licenses>{lic}</licenses>" if lic else ""
    pack = f"<packaging>{packaging}</packaging>" if packaging else ""
    return (
        '<?xml version="1.0"?><project xmlns="http://maven.apache.org/POM/4.0.0">'
        f"<groupId>{group}</groupId><artifactId>{name}</artifactId><version>{version}</version>"
        f"{pack}{lic}{extra}</project>"
    )


def jar(members: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for k, v in members.items():
            z.writestr(k, v)
    return buf.getvalue()


class CacheCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = Path(self.tmp.name)
        self.cache = gn.Cache(self.home)

    def put(self, group: str, name: str, version: str, pom_text: str, archive: bytes | None = None, ext: str = "jar"):
        base = self.home / "caches" / "modules-2" / "files-2.1" / group / name / version
        (base / "1").mkdir(parents=True)
        (base / "1" / f"{name}-{version}.pom").write_text(pom_text, encoding="utf-8")
        if archive is not None:
            (base / "2").mkdir()
            (base / "2" / f"{name}-{version}.{ext}").write_bytes(archive)

    def rows(self, notices, title="Section"):
        return {r[0]: r for r in notices.sections.get(title, [])}


class TextMatching(unittest.TestCase):
    def test_a_licence_text_with_runs_of_spaces_is_recognised(self):
        self.assertTrue(gn.text_matches("MIT", MIT_BODY))

    def test_a_text_without_the_licence_words_is_not_recognised(self):
        self.assertFalse(gn.text_matches("MIT", "All rights reserved."))


class ModuleRows(CacheCase):
    def test_the_own_licence_file_inside_a_jar_is_kept_for_that_package(self):
        text = "Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)\nAll rights reserved.\n\n" + MIT_BODY
        self.put("org.example", "logapi", "2.0", pom("org.example", "logapi", "2.0", [("MIT License", "")]),
                 jar({"META-INF/LICENSE.txt": text.encode(), "a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "logapi", "2.0")
        self.assertEqual(self.rows(n)["org.example:logapi:2.0"][1], "MIT")
        kept = [t for _, t in n.files.get("org.example:logapi:2.0", [])]
        self.assertTrue(any("QOS.ch" in t for t in kept), kept)

    def test_two_licences_the_user_may_choose_between_are_joined_with_or(self):
        choice = b"SPDX-License-Identifier: Apache-2.0 OR LGPL-2.1\n\nYou can freely decide which license you want to apply to the project.\n"
        self.put("org.example", "nat", "5.0",
                 pom("org.example", "nat", "5.0", [("LGPL-2.1-or-later", ""), ("Apache-2.0", "")]),
                 jar({"META-INF/LICENSE": choice}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "nat", "5.0")
        self.assertEqual(self.rows(n)["org.example:nat:5.0"][1], "Apache-2.0 OR LGPL-2.1-or-later")

    def test_two_licences_with_no_stated_choice_are_not_written_as_a_choice(self):
        self.put("org.example", "both", "1.0",
                 pom("org.example", "both", "1.0", [("MIT", ""), ("Apache-2.0", "")]), jar({"a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "both", "1.0")
        self.assertNotIn(" OR ", self.rows(n)["org.example:both:1.0"][1])

    def test_a_bom_ships_no_code_and_is_left_out(self):
        self.put("org.example", "lib-bom", "1.0",
                 pom("org.example", "lib-bom", "1.0", [("Apache-2.0", "")], packaging="pom",
                     extra="<dependencyManagement><dependencies></dependencies></dependencyManagement>"))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "lib-bom", "1.0")
        self.assertEqual(self.rows(n), {})

    def test_an_mpl_package_names_where_its_source_is(self):
        self.put("org.example", "sod", "5.1",
                 pom("org.example", "sod", "5.1", [("Mozilla Public License, Version 2.0", "")],
                     extra="<scm><url>http://github.com/example/sod</url></scm>"), jar({"a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "sod", "5.1")
        self.assertIn("Source: http://github.com/example/sod", self.rows(n)["org.example:sod:5.1"][2])

    def test_an_mpl_package_with_no_source_address_stops_the_run(self):
        self.put("org.example", "nosrc", "1.0",
                 pom("org.example", "nosrc", "1.0", [("Mozilla Public License, Version 2.0", "")]), jar({"a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "nosrc", "1.0")
        self.assertTrue(any("nosrc" in p for items in n.problems.values() for p in items), n.problems)

    def test_a_native_library_inside_a_jar_is_named_with_its_own_licence(self):
        self.put("com.goterl", "lazysodium-java", "5.1.4",
                 pom("com.goterl", "lazysodium-java", "5.1.4", [("Mozilla Public License, Version 2.0", "")],
                     extra="<scm><url>http://github.com/terl/lazysodium-java</url></scm>"),
                 jar({"linux64/libsodium.so": b"\x7fELF"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "com.goterl", "lazysodium-java", "5.1.4")
        named = [r for r in n.sections["Section"] if r[0].startswith("libsodium")]
        self.assertEqual(len(named), 1, n.sections["Section"])
        self.assertEqual(named[0][1], "ISC")
        self.assertTrue(any("Frank Denis" in t for _, t in n.files[named[0][0]]))

    def test_a_package_with_no_licence_file_shows_no_holder_of_another_package(self):
        text = "Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)\nAll rights reserved.\n\n" + MIT_BODY
        self.put("org.example", "logapi", "2.0", pom("org.example", "logapi", "2.0", [("MIT License", "")]),
                 jar({"META-INF/LICENSE.txt": text.encode()}))
        self.put("org.example", "loader", "2.0",
                 pom("org.example", "loader", "2.0", [("MIT", "")],
                     extra="<developers><developer><name>Loader Example Ltd</name><email>a@example.com</email></developer></developers>"),
                 jar({"a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.example", "logapi", "2.0")
        gn.add_module(n, self.cache, "Section", "org.example", "loader", "2.0")
        self.assertEqual(self.rows(n)["org.example:loader:2.0"][2], ("Copyright holders as named by the package: Loader Example Ltd",))
        self.assertEqual(self.rows(n)["org.example:logapi:2.0"][2], ())
        texts, _, missing = gn.licence_texts(n)
        self.assertEqual(missing, [])
        self.assertTrue(gn.text_matches("MIT", texts["MIT"][1]))
        self.assertNotIn("QOS.ch", texts["MIT"][1])
        self.assertTrue(any("QOS.ch" in t for _, t in n.files["org.example:logapi:2.0"]))

    BOUNCY_CASTLE_TEXT = (
        "MIT License (https://opensource.org/licenses/MIT)\n\n"
        "Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org).\n"
        + MIT_BODY
    )

    def test_the_bouncy_castle_pom_name_is_a_licence_of_its_own(self):
        sid = gn.spdx_of(("Bouncy Castle Licence", "https://www.bouncycastle.org/licence.html"))
        self.assertEqual(sid, "Bouncy Castle Licence")
        self.assertEqual(gn.spdx_ids(sid), ["Bouncy Castle Licence"])

    def test_a_bouncy_castle_notice_names_its_own_licence_and_not_mit(self):
        self.put("org.bouncycastle", "bcprov-jdk18on", "1.87",
                 pom("org.bouncycastle", "bcprov-jdk18on", "1.87",
                     [("Bouncy Castle Licence", "https://www.bouncycastle.org/licence.html")]),
                 jar({"META-INF/LICENSE.md": self.BOUNCY_CASTLE_TEXT.encode(), "a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "org.bouncycastle", "bcprov-jdk18on", "1.87")
        self.assertEqual(n.problems, {})
        row = self.rows(n)["org.bouncycastle:bcprov-jdk18on:1.87"]
        self.assertEqual(f"{row[0]}  {row[1]}", "org.bouncycastle:bcprov-jdk18on:1.87  Bouncy Castle Licence")
        self.assertNotIn("MIT", row[1])
        texts, no_marker, missing = gn.licence_texts(n)
        self.assertNotIn("Bouncy Castle Licence", no_marker + missing)
        self.assertNotIn("MIT", texts)
        groups = gn.text_groups(texts, n.files)
        own = [g for g in groups if "Bouncy Castle Licence" in g[0]]
        self.assertEqual([(g[0], g[1]) for g in own],
                         [(["Bouncy Castle Licence"], ["org.bouncycastle:bcprov-jdk18on:1.87 (META-INF/LICENSE.md)"])])
        self.assertEqual(own[0][2], gn.clean_text(self.BOUNCY_CASTLE_TEXT))
        self.assertFalse(any("MIT" in g[0] for g in groups))

    def test_no_native_component_is_named_for_a_jar_that_does_not_hold_it(self):
        self.put("com.goterl", "lazysodium-java", "9.0",
                 pom("com.goterl", "lazysodium-java", "9.0", [("Mozilla Public License, Version 2.0", "")],
                     extra="<scm><url>http://github.com/terl/lazysodium-java</url></scm>"), jar({"a/B.class": b"x"}))
        n = gn.Notices()
        gn.add_module(n, self.cache, "Section", "com.goterl", "lazysodium-java", "9.0")
        self.assertEqual([r[0] for r in n.sections["Section"]], ["com.goterl:lazysodium-java:9.0"])


class TextsOnce(unittest.TestCase):
    def test_a_text_two_packages_share_is_written_once(self):
        files = {"a@1.0": [("LICENSE", "Copyright A\n\n" + MIT_BODY)], "b@1.0": [("LICENSE", "Copyright A\n" + MIT_BODY)]}
        groups = gn.text_groups({}, files)
        self.assertEqual(len(groups), 1)
        self.assertEqual(groups[0][1], ["a@1.0 (LICENSE)", "b@1.0 (LICENSE)"])

    def test_a_package_file_equal_to_a_licence_text_is_not_repeated(self):
        generic = {"MIT": ("x", MIT_BODY)}
        groups = gn.text_groups(generic, {"a@1.0": [("LICENSE", MIT_BODY)]})
        self.assertEqual([(g[0], g[1]) for g in groups], [(["MIT"], ["a@1.0 (LICENSE)"])])


class DesktopTargets(CacheCase):
    APACHE = [("The Apache License, Version 2.0", "")]

    def linux_graph(self, skiko: str, compose: str, licence=None, icu: bytes = b"icudt74l") -> set:
        lic = licence or self.APACHE
        self.put("org.jetbrains.skiko", "skiko-awt-runtime-linux-x64", skiko,
                 pom("org.jetbrains.skiko", "skiko-awt-runtime-linux-x64", skiko, lic),
                 jar({"libskiko-linux-x64.so": b"\x7fELF" + b"\0" * 65529 + icu + b"/brkitr/laodict.dict"}))
        self.put("org.jetbrains.compose.desktop", "desktop-jvm-linux-x64", compose,
                 pom("org.jetbrains.compose.desktop", "desktop-jvm-linux-x64", compose, lic), jar({"a/B.class": b"x"}))
        self.put("org.example", "shared", "1.0", pom("org.example", "shared", "1.0", self.APACHE), jar({"a/B.class": b"x"}))
        return {("org.jetbrains.skiko", "skiko-awt-runtime-linux-x64", skiko),
                ("org.jetbrains.compose.desktop", "desktop-jvm-linux-x64", compose),
                ("org.example", "shared", "1.0")}

    def windows_rows(self, graph: set):
        n = gn.Notices()
        for coord in sorted(graph):
            gn.add_module(n, self.cache, gn.LINUX_SECTION, *coord)
        gn.add_windows_desktop(n, self.cache, graph)
        return n, self.rows(n, gn.WINDOWS_SECTION)

    def test_only_the_host_is_resolved_with_no_target_property(self):
        desktop = [s for s in gn.GRADLE_SECTIONS if s[1] == ":app-desktop"]
        self.assertEqual([(s[0], s[3]) for s in desktop], [(gn.LINUX_SECTION, ())])

    def test_the_windows_rows_are_the_linux_rows_with_the_windows_artifacts(self):
        n, rows = self.windows_rows(self.linux_graph("0.8.18", "1.7.3"))
        self.assertEqual(n.problems, {})
        self.assertEqual(rows["org.jetbrains.skiko:skiko-awt-runtime-windows-x64:0.8.18"][1], "Apache-2.0")
        self.assertEqual(rows["org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.7.3"][1], "Apache-2.0")
        self.assertIn("org.example:shared:1.0", rows)
        self.assertFalse(any("linux" in name for name in rows), sorted(rows))
        self.assertEqual(rows["Skia, inside the native library of org.jetbrains.skiko:skiko-awt-runtime-windows-x64:0.8.18"][1], "BSD-3-Clause")
        icu = [r for name, r in rows.items() if name.startswith("ICU 74 data")]
        self.assertEqual([r[1] for r in icu], ["Unicode-3.0"])
        self.assertIn("skiko-awt-runtime-windows-x64:0.8.18", icu[0][0])
        self.assertTrue(any("UNICODE LICENSE V3" in t for _, t in n.files[icu[0][0]]))

    def test_the_linux_rows_name_the_icu_data_of_the_linux_runtime(self):
        n, _ = self.windows_rows(self.linux_graph("0.8.18", "1.7.3"))
        rows = self.rows(n, gn.LINUX_SECTION)
        icu = [r for name, r in rows.items() if name.startswith("ICU 74 data")]
        self.assertEqual([r[1] for r in icu], ["Unicode-3.0"], sorted(rows))
        self.assertIn("skiko-awt-runtime-linux-x64:0.8.18", icu[0][0])
        self.assertTrue(any("UNICODE LICENSE V3" in t for _, t in n.files[icu[0][0]]))

    def test_the_windows_rows_follow_the_linux_versions(self):
        n, rows = self.windows_rows(self.linux_graph("0.8.19", "1.7.4"))
        self.assertEqual(n.problems, {})
        self.assertIn("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:0.8.19", rows)
        self.assertIn("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.7.4", rows)
        self.assertFalse(any(name.endswith((":0.8.18", ":1.7.3")) for name in rows), sorted(rows))

    def test_a_skiko_whose_library_lacks_icu_74_stops_the_run(self):
        n, rows = self.windows_rows(self.linux_graph("0.8.19", "1.7.4", icu=b"icudt75l"))
        problems = [p for items in n.problems.values() for p in items]
        self.assertTrue(any("skiko-awt-runtime-linux-x64:0.8.19" in p and "icudt74l" in p for p in problems), n.problems)
        everywhere = list(rows) + list(self.rows(n, gn.LINUX_SECTION))
        self.assertFalse(any(name.startswith("ICU") for name in everywhere), sorted(everywhere))

    def test_a_desktop_artifact_for_another_architecture_stops_the_run(self):
        graph = self.linux_graph("0.8.18", "1.7.3")
        self.put("org.jetbrains.skiko", "skiko-awt-runtime-linux-arm64", "0.8.18",
                 pom("org.jetbrains.skiko", "skiko-awt-runtime-linux-arm64", "0.8.18", self.APACHE), jar({"a/B.class": b"x"}))
        n, rows = self.windows_rows(graph | {("org.jetbrains.skiko", "skiko-awt-runtime-linux-arm64", "0.8.18")})
        problems = [p for items in n.problems.values() for p in items]
        self.assertTrue(any("skiko-awt-runtime-linux-arm64" in p and "x64" in p for p in problems), n.problems)
        self.assertFalse(any("arm64" in name for name in rows), sorted(rows))

    def test_a_linux_artifact_that_is_not_apache_stops_the_windows_row(self):
        n, rows = self.windows_rows(self.linux_graph("0.8.18", "1.7.3", licence=[("MIT License", "")]))
        self.assertFalse(any("windows-x64" in name for name in rows), sorted(rows))
        self.assertTrue(any("skiko-awt-runtime-linux-x64" in p for items in n.problems.values() for p in items), n.problems)

    def test_a_desktop_resolved_for_another_system_stops_the_run(self):
        n = gn.Notices()
        gn.add_windows_desktop(n, self.cache, {("org.jetbrains.skiko", "skiko-awt-runtime-windows-x64", "0.8.18")})
        self.assertTrue(any("skiko-awt-runtime-windows-x64" in p for items in n.problems.values() for p in items), n.problems)


if __name__ == "__main__":
    unittest.main(verbosity=2)
