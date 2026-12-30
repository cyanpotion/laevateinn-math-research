"""Check the reviewed dependency catalog without a build, Maven cache or network."""
import csv
import hashlib
import json
from pathlib import Path
import sys
import unittest
from urllib.parse import urlsplit
from xml.etree import ElementTree

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package


DIRECTORY = package.HERE / "licenses/dependencies"


class DependencyLicenseTest(unittest.TestCase):
    def test_unicode_notices_identify_the_embedded_data_and_original_terms(self):
        root = package.HERE / "supplemental-licenses"
        group = json.loads((root / "SOURCES.json").read_bytes())["unicode"]
        self.assertEqual({"fontbox-3.0.8.jar", "pdfbox-3.0.8.jar"}, set(group["jars"]))
        self.assertEqual(["jar!/META-INF/LICENSE", "jar!/META-INF/NOTICE"], group["existing"])
        directory = root / "unicode"
        self.assertEqual({"LICENSE.txt", "NOTICE.txt"}, set(group["files"]))
        for name, expected in group["files"].items():
            self.assertEqual(expected, package.digest(directory / name))
        license_text = (directory / "LICENSE.txt").read_text("utf-8")
        self.assertIn("UNICODE LICENSE V3", license_text)
        self.assertIn("Copyright © 1991-2026 Unicode, Inc.", license_text)
        notice = (directory / "NOTICE.txt").read_text("utf-8")
        self.assertIn("https://www.unicode.org/license.txt\nSHA-256 " + group["files"]["LICENSE.txt"], notice)
        self.assertIn("original META-INF/NOTICE refers to Scripts-10.0.0.txt", notice)
        for resource, version, digest in (
            ("fontbox-3.0.8.jar!/org/apache/fontbox/unicode/Scripts.txt", "15.1.0",
             "0eacb65169ae6eb1d399cd70826b3da15fff19f6f586eecf819b70c83b1d9b32"),
            ("pdfbox-3.0.8.jar!/org/apache/pdfbox/resources/text/BidiMirroring.txt", "8.0.0",
             "350d1302116194b0b21def287434b55c5088098fbc726e879f7420a391965643"),
        ):
            name = Path(resource).name
            self.assertIn(f"lib/{resource}\n{Path(name).stem}-{version}.txt", notice)
            self.assertIn(f"https://www.unicode.org/Public/{version}/ucd/{name}\nSHA-256 {digest}", notice)

    def test_source_coordinates_and_notices(self):
        markers = {
            "autolink": ("The MIT License (MIT)", "Copyright (c) 2015 Robin Stocker"),
            "commonx": ('"CLASSPATH" EXCEPTION TO THE GPL', "Version 2, June 1991"),
            "core": ("NOTICES FOR BARCODE4J", "Copyright 2002-2010 Jeremias Märki", "Apache License",
                     "Version 2.0, January 2004", "jai-imageio"),
            "dom4j": ("MetaStuff, Ltd. and DOM4J contributors",),
            "gdx-jnigen-loader": ("Apache License", "Version 2.0, January 2004"),
            "groovy-jsr223": ("Apache Groovy", "JSR223 License", "2006, Sun Microsystems"),
            "jamepad": ("Apache License", "2016 William Hartman", "1997-2024 Sam Lantinga"),
            "java-jwt": ("2015 Auth0, Inc.",),
            "multi_language": ("2018 XenoAmess",),
            "SDL_GameControllerDB_Util": ("2019 XenoAmess", "1997-2022 Sam Lantinga"),
            "steamworks4j": ("2014-2025 Daniel Ludwig",),
            "x8l": ("2018 XenoAmess",),
        }
        notices = set()
        artifacts = []
        with (DIRECTORY / "SOURCES.tsv").open(encoding="utf-8", newline="") as table:
            rows = csv.DictReader(table, delimiter="\t")
            self.assertEqual(["jar", "sha256", "source_sha256", "source_url", "license"], rows.fieldnames)
            for row in rows:
                with self.subTest(jar=row["jar"]):
                    self.assertNotIn(None, row)
                    for key in ("sha256", "source_sha256"):
                        self.assertRegex(row[key], r"^[a-f0-9]{64}$")
                    url = urlsplit(row["source_url"])
                    self.assertEqual(("https", "repo.maven.apache.org", "", ""),
                                     (url.scheme, url.netloc, url.query, url.fragment))
                    self.assertTrue(url.path.startswith("/maven2/"))
                    artifact, version, sources = url.path.split("/")[-3:]
                    artifacts.append(artifact)
                    classifier = "-java" if artifact == "steamworks4j" else ""
                    self.assertEqual(f"{artifact}-{version}{classifier}.jar", row["jar"])
                    self.assertEqual(f"{artifact}-{version}-sources.jar", sources)
                    self.assertRegex(row["license"], r"^[a-zA-Z0-9_+-][a-zA-Z0-9_.+-]*\.txt$")
                    notices.add(row["license"])
                    text = (DIRECTORY / row["license"]).read_text("utf-8")
                    for marker in markers[artifact]:
                        self.assertIn(marker, text)
        self.assertCountEqual(markers.keys(), artifacts)
        self.assertEqual({p.name for p in DIRECTORY.glob("*.txt")}, notices)

    def test_commonmark_extensions_and_autolink_match_the_release_catalogs(self):
        pom = ElementTree.parse(package.GAME / "pom.xml")
        dependencies = {(d.findtext("{*}groupId"), d.findtext("{*}artifactId")): d.findtext("{*}version")
                        for d in pom.findall("./{*}dependencies/{*}dependency")
                        if d.findtext("{*}scope", "compile") == "compile"}
        version = pom.findtext("./{*}properties/{*}commonmark.version")
        self.assertEqual("0.24.0", version)
        names = {"commonmark", "commonmark-ext-gfm-tables", "commonmark-ext-gfm-strikethrough",
                 "commonmark-ext-autolink", "commonmark-ext-task-list-items"}
        for name in names:
            self.assertEqual("${commonmark.version}", dependencies["org.commonmark", name])
        source = package.HERE / "supplemental-licenses"
        group = json.loads((source / "SOURCES.json").read_bytes())["commonmark"]
        self.assertEqual({f"{name}-{version}.jar" for name in names}, set(group["jars"]))
        self.assertEqual(["jar!/META-INF/LICENSE.txt"], group["existing"])
        self.assertIn("Copyright (c) 2015, Robin Stocker", (source / "commonmark/LICENSE.txt").read_text("utf-8"))
        self.assertIn("Copyright (c) 2015, Atlassian Pty Ltd", (source / "commonmark/PROVENANCE.txt").read_text("utf-8"))
        autolink = dependencies["org.nibor.autolink", "autolink"]
        self.assertEqual(package.AUTOLINK, f"autolink-{autolink}.jar")
        with (DIRECTORY / "SOURCES.tsv").open(encoding="utf-8", newline="") as table:
            row = next(row for row in csv.DictReader(table, delimiter="\t") if row["jar"] == package.AUTOLINK)
        self.assertEqual("https://repo.maven.apache.org/maven2/org/nibor/autolink/autolink/0.11.0/autolink-0.11.0-sources.jar",
                         row["source_url"])
        self.assertEqual(package.AUTOLINK_LICENSE_SHA256, package.digest(DIRECTORY / row["license"]))

    def test_zxing_version_and_unmodified_release_notices(self):
        pom = ElementTree.parse(package.GAME / "pom.xml")
        dependencies = [dep for dep in pom.findall("./{*}dependencies/{*}dependency")
                        if dep.findtext("{*}groupId") == "com.google.zxing"]
        self.assertEqual(1, len(dependencies))
        dependency = dependencies[0]
        self.assertEqual("core", dependency.findtext("{*}artifactId"))
        self.assertEqual("compile", dependency.findtext("{*}scope", "compile"))
        self.assertEqual(package.ZXING, f"core-{dependency.findtext('{*}version')}.jar")
        with (DIRECTORY / "SOURCES.tsv").open(encoding="utf-8", newline="") as table:
            row = next(row for row in csv.DictReader(table, delimiter="\t") if row["jar"] == package.ZXING)
        self.assertEqual("https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.1/core-3.5.1-sources.jar",
                         row["source_url"])
        notice = DIRECTORY / row["license"]
        self.assertEqual(package.ZXING_LICENSE_SHA256, package.digest(notice))
        data = notice.read_bytes()
        # zxing-3.5.1 root NOTICE (664 bytes), a single LF, then LICENSE including its appendix.
        self.assertEqual("4db4b60aace29ec6c5c4f13ca9cac1930d3c0c54bcc67dceead0c10771120e66",
                         hashlib.sha256(data[:664]).hexdigest())
        self.assertEqual(b"\n", data[664:665])
        self.assertEqual("3f62881f0566227a24b12e5a754cc79f39aaa94883038e95c94812e1f50af42f",
                         hashlib.sha256(data[665:]).hexdigest())

    def test_commonx_java9_overrides_match_the_published_digests(self):
        sources = DIRECTORY / "commonx-java9"
        documentation = (DIRECTORY / "SOURCES.md").read_text("utf-8")
        self.assertEqual({"AtomicBooleanUtilsx.java", "AtomicBooleanx.java"},
                         {p.name for p in sources.glob("*.java")})
        actual = {p.name: package.digest(p) for p in sources.glob("*.java")}
        self.assertEqual(package.COMMONX_JAVA9, actual)
        for name, digest in actual.items():
            self.assertIn(f"(commonx-java9/{name}) | `{digest}`", documentation)


if __name__ == "__main__":
    unittest.main()
