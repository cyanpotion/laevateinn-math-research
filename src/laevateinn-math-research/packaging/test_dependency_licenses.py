"""Check the reviewed dependency catalog without a build, Maven cache or network."""
import csv
from pathlib import Path
import sys
import unittest
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package


DIRECTORY = package.HERE / "licenses/dependencies"


class DependencyLicenseTest(unittest.TestCase):
    def test_source_coordinates_and_notices(self):
        markers = {
            "commonx": ('"CLASSPATH" EXCEPTION TO THE GPL', "Version 2, June 1991"),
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
