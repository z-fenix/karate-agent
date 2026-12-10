from copy import deepcopy
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

import test_flow_release as release


class DistributionAttestationTest(unittest.TestCase):
    names = (
        "packagedClasspathContainsAllQaResources",
        "packagedServiceLoaderInstantiatesTheTestFlowCommand",
        "launchedJarOffersAllRequiredOperationsWithoutStartingAFlow",
        "missingViewerFixtureIsRejectedByTheSameResourceContract",
        "missingServiceDescriptorFixtureIsRejected",
        "descriptorWithMissingProviderClassCannotUseMavenClasspath",
        "originalUnshadedJarIsNotAcceptedAsTheDistribution",
        "packagedExportPreservesCompletedFlowReport",
    )

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.checkout = Path(temp.name) / "build & test" / "actual shaded agent"
        self.jar = self.checkout / "karate-agent/target/karate-agent-1.jar"
        self.jar.parent.mkdir(parents=True)
        self.jar.write_bytes(b"old build")
        self.stale_digest = release.sha(self.jar)
        self.jar.write_bytes(b"new build")
        self.artifact = {"path": str(self.jar), "bytes": self.jar.stat().st_size, "sha256": release.sha(self.jar)}
        self.marker = "Actual shaded agent: {path}; bytes={bytes}; sha256={sha256}".format(**self.artifact)
        self.xml = self.checkout / "karate-ext/target/surefire-reports" / f"TEST-{release.DISTRIBUTION}.xml"
        self.xml.parent.mkdir(parents=True)

    def report(self):
        suite = ET.Element("testsuite", name=release.DISTRIBUTION, failures="0", errors="0", skipped="0")
        for name in self.names:
            case = ET.SubElement(suite, "testcase", name=name, classname=release.DISTRIBUTION)
            ET.SubElement(case, "system-out").text = f"checking distribution\n{self.marker}\ndone\n"
        return suite

    def verify(self, suite):
        # Maven and the counters stay green even when the individual test evidence is bad.
        suite.set("tests", str(len(suite.findall("testcase"))))

        def junit(cmd, **kwargs):
            ET.ElementTree(suite).write(self.xml, encoding="utf-8")
            return subprocess.CompletedProcess(cmd, 0)

        with tempfile.TemporaryDirectory(dir=self.checkout) as out, patch("subprocess.run", side_effect=junit):
            return release.maven(self.checkout, Path(out), "distribution", [], release.DISTRIBUTION, self.artifact)

    def test_each_required_case_attests_to_the_packaged_bytes(self):
        suite = self.report()
        properties = ET.SubElement(suite, "properties")
        ET.SubElement(properties, "property", name="basedir", value=str(self.checkout))
        ET.SubElement(properties, "property", name="log.label", value="Actual shaded agent:")
        ET.SubElement(suite, "system-out").text = f"Working directory: {self.checkout}"
        for case in suite.findall("testcase"):
            case.find("system-out").text += "Finished inspecting the actual shaded agent.\n"
            ET.SubElement(case, "system-err").text = "Verbose output uses the label 'Actual shaded agent:'."
        result = self.verify(suite)
        self.assertEqual("PASS", result["status"], result)
        self.assertEqual(8, result["tests"])
        self.assertEqual({name: self.artifact for name in self.names}, result["caseArtifacts"])

    def test_each_required_case_must_be_present_once_and_successful(self):
        for name in self.names:
            for change in ("absent", "duplicate", "nested duplicate", "wrong-class", "failure", "error", "skipped"):
                with self.subTest(name=name, change=change):
                    suite = self.report()
                    case = suite.find(f"testcase[@name='{name}']")
                    if change == "absent":
                        suite.remove(case)
                    elif change == "duplicate":
                        suite.append(deepcopy(case))
                    elif change == "nested duplicate":
                        ET.SubElement(case, "testcase", name=name, classname=release.DISTRIBUTION)
                    elif change == "wrong-class":
                        case.set("classname", "OtherTest")
                    else:
                        ET.SubElement(case, change)
                    result = self.verify(suite)
                    self.assertEqual("FAIL", result["status"], result)

    def test_each_required_case_rejects_missing_duplicate_malformed_and_wrong_tuples(self):
        other = self.checkout.parent / "older checkout" / self.jar.relative_to(self.checkout)
        other.parent.mkdir(parents=True)
        shutil.copyfile(self.jar, other)
        original = self.jar.with_name("original-" + self.jar.name)
        original.write_bytes(b"unshaded")
        path, size, digest = str(self.jar), self.artifact["bytes"], self.artifact["sha256"]
        malformed = self.marker.replace("; bytes=", "; size=")
        variants = {
            "absent": "other output",
            "duplicate": self.marker + "\n" + self.marker,
            "malformed plus valid": malformed + "\n" + self.marker,
            "conflicting": self.marker + "\n" + self.marker.replace(digest, self.stale_digest),
            "log-prefixed conflict": self.marker + "\n[INFO] " + self.marker.replace(digest, self.stale_digest),
            "relative path": self.marker.replace(path, str(self.jar.relative_to(self.checkout))),
            "same bytes from another checkout": self.marker.replace(path, str(other)),
            "wrong artifact": f"Actual shaded agent: {original}; bytes={original.stat().st_size}; sha256={release.sha(original)}",
            "wrong byte count": self.marker.replace(f"bytes={size}", f"bytes={size + 1}"),
            "invalid byte count": self.marker.replace(f"bytes={size}", f"bytes=+{size}"),
            "stale bytes at the right path and size": self.marker.replace(digest, self.stale_digest),
            "short digest": self.marker[:-1],
            "long digest": self.marker + "f",
            "uppercase digest": self.marker.replace(digest, digest.upper()),
            "trailing text": self.marker + " more",
            "leading text": "log: " + self.marker,
            "indented plus valid": " " + self.marker + "\n" + self.marker,
        }
        for name in self.names:
            for label, text in variants.items():
                with self.subTest(name=name, variant=label):
                    suite = self.report()
                    suite.find(f"testcase[@name='{name}']/system-out").text = text
                    result = self.verify(suite)
                    self.assertEqual("FAIL", result["status"], result)

    def test_each_required_case_rejects_moved_or_copied_markers(self):
        for name in self.names:
            for location in ("suite", "sibling", "stderr", "log-prefixed stderr", "nested", "unrequired"):
                for keep_original in (False, True):
                    with self.subTest(name=name, location=location, keep_original=keep_original):
                        suite = self.report()
                        case = suite.find(f"testcase[@name='{name}']")
                        stdout = case.find("system-out")
                        if not keep_original:
                            case.remove(stdout)
                        if location == "suite":
                            suite.append(deepcopy(stdout))
                        elif location == "sibling":
                            sibling = next(c for c in suite.findall("testcase") if c is not case)
                            sibling.append(deepcopy(stdout))
                        elif location == "stderr":
                            ET.SubElement(case, "system-err").text = self.marker
                        elif location == "log-prefixed stderr":
                            ET.SubElement(case, "system-err").text = "[INFO] " + self.marker
                        elif location == "nested":
                            ET.SubElement(case, "wrapper").append(deepcopy(stdout))
                        else:
                            extra = ET.SubElement(suite, "testcase", name="other", classname=release.DISTRIBUTION)
                            extra.append(deepcopy(stdout))
                        result = self.verify(suite)
                        self.assertEqual("FAIL", result["status"], result)


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.original = self.root / "original"
        directory = self.original / "release-evidence"
        directory.mkdir(parents=True)
        (directory / "journal").write_bytes(b"sealed")
        self.archive = self.root / "evidence.tgz"
        with tarfile.open(self.archive, "w:gz") as tar:
            tar.add(directory, arcname="release-evidence")

    def test_restore_requires_pinned_archive_and_exact_original(self):
        expected = release.sha(self.archive)
        with self.assertRaisesRegex(release.VerificationError, "SHA-256"):
            release.restore(self.original, self.archive, "0" * 64, self.root / "bad")
        restored = self.root / "restored"
        self.assertEqual(1, release.restore(self.original, self.archive, expected, restored))
        self.assertFalse((restored / "release-evidence/journal").samefile(self.original / "release-evidence/journal"))
        with self.assertRaises(FileExistsError):
            release.restore(self.original, self.archive, expected, restored)
        (self.original / "release-evidence/extra").write_bytes(b"extra")
        with self.assertRaisesRegex(release.VerificationError, "contents differ"):
            release.restore(self.original, self.archive, expected, self.root / "different")
        (self.original / "release-evidence/journal").unlink()
        with self.assertRaises(release.VerificationError):
            release.restore(self.original, self.archive, expected, self.root / "missing")

    def test_extraction_rejects_links_and_duplicate_names(self):
        for duplicate in (True, False):
            buf = io.BytesIO()
            with tarfile.open(fileobj=buf, mode="w") as tar:
                info = tarfile.TarInfo("release-evidence/file")
                tar.addfile(info, io.BytesIO())
                if not duplicate:
                    info.name = "release-evidence/link"
                    info.type = tarfile.SYMTYPE
                    info.linkname = "file"
                tar.addfile(info)
            buf.seek(0)
            with self.assertRaises(release.VerificationError):
                release.extract(buf, self.root / str(duplicate), evidence=True)

    def test_capture_from_a_growing_original_store_requires_the_exact_sealed_successor(self):
        evidence = self.original / "release-evidence"
        (evidence / "full-independent-v24").mkdir()
        (evidence / "full-independent-v24/journal").write_text("next run")
        later = self.root / "later.tar.gz"
        with tarfile.open(later, "w:gz") as tar:
            tar.add(evidence, arcname="release-evidence")
        policies = {v: {"archiveSha256": release.sha(a)} for v, a in (("v23", self.archive), ("v24", later))}
        with patch.object(release, "load_policy", side_effect=policies.__getitem__):
            with self.assertRaisesRegex(release.VerificationError, "contents differ"):
                release.seal_original(self.original, self.archive, "v23")
            with self.assertRaisesRegex(release.VerificationError, "Unrecognized"):
                release.seal_original(self.original, self.archive, "v23", self.archive)
            (evidence / "extra").write_text("unsealed")
            with self.assertRaisesRegex(release.VerificationError, "differ"):
                release.seal_original(self.original, self.archive, "v23", later)
            (evidence / "extra").unlink()
            (evidence / "journal").write_text("changed")
            with self.assertRaisesRegex(release.VerificationError, "differ"):
                release.seal_original(self.original, self.archive, "v23", later)
            self.assertFalse((self.original / "originals/v23").exists())
            (evidence / "journal").write_bytes(b"sealed")
            snapshot = release.seal_original(self.original, self.archive, "v23", later)
            copied = snapshot / "release-evidence/journal"
            self.assertFalse(copied.samefile(evidence / "journal"))
            self.assertEqual(b"sealed", copied.read_bytes())
            self.assertEqual(0, copied.stat().st_mode & 0o222)
            self.assertEqual(0, copied.parent.stat().st_mode & 0o222)
            self.assertFalse((snapshot / "release-evidence/full-independent-v24").exists())
            self.assertEqual(snapshot, release.seal_original(self.original, self.archive, "v23"))
            copied.chmod(0o600)
            copied.write_text("damaged snapshot")
            with self.assertRaisesRegex(release.VerificationError, "writable snapshot file"):
                release.seal_original(self.original, self.archive, "v23", later)

    def test_later_archive_cannot_expand_a_preexisting_cohort_directory(self):
        cohort = self.original / "release-evidence/old"
        cohort.mkdir()
        (cohort / "case").write_bytes(b"old")
        with tarfile.open(self.archive, "w:gz") as tar:
            tar.add(cohort.parent, arcname="release-evidence")
        (cohort / "unknown").write_bytes(b"unexpected")
        later = self.root / "later.tgz"
        with tarfile.open(later, "w:gz") as tar:
            tar.add(cohort.parent, arcname="release-evidence")
        policies = {v: {"archiveSha256": release.sha(a)} for v, a in (("v23", self.archive), ("v24", later))}
        with patch.object(release, "load_policy", side_effect=policies.__getitem__):
            with self.assertRaisesRegex(release.VerificationError, "historical snapshot"):
                release.seal_original(self.original, self.archive, "v23", later)

    def test_extracted_archive_and_copied_seal_are_not_original_capture_roots(self):
        snapshot = self.original / "originals/v23"
        snapshot.parent.mkdir()
        expected = release.sha(self.archive)
        release.archived_files(self.archive, expected, snapshot)
        with patch.object(release, "load_policy", return_value={"archiveSha256": expected}):
            with self.assertRaisesRegex(release.VerificationError, "capture receipt"):
                release.seal_original(self.original, self.archive, "v23")
        policy = dict(operation="full-independent-v23", archiveSha256=expected,
                      referenceCommit="a" * 40, productInputsSha256="b" * 64)
        with self.assertRaisesRegex(release.VerificationError, "capture receipt"):
            release.run(self.root, "HEAD", self.original, self.archive, self.root / "receipt", policy, version="v23")
        snapshot.rename(self.root / "unsealed")
        with patch.object(release, "load_policy", return_value=policy):
            release.seal_original(self.original, self.archive, "v23")
            file = snapshot / "release-evidence/journal"
            os.link(file, self.root / "external-link")
            with self.assertRaisesRegex(release.VerificationError, "Linked or writable"):
                release.seal_original(self.original, self.archive, "v23")
            (self.root / "external-link").unlink()
            # Even a mode-preserving copy of a receipt belongs to a different directory inode.
            archived = snapshot.with_name("other")
            snapshot.rename(archived)
            shutil.copytree(archived, snapshot)
            with self.assertRaisesRegex(release.VerificationError, "does not belong"):
                release.seal_original(self.original, self.archive, "v23")

    def test_empty_directories_belong_to_the_versioned_evidence_inventory(self):
        evidence = self.original / "release-evidence"
        (evidence / "approvals").mkdir()
        with tarfile.open(self.archive, "w:gz") as tar:
            tar.add(evidence, arcname="release-evidence")
        expected = release.sha(self.archive)
        (evidence / "approvals").rmdir()
        with self.assertRaisesRegex(release.VerificationError, "contents differ"):
            release.restore(self.original, self.archive, expected, self.root / "missing-empty")
        (evidence / "approvals").mkdir()
        with patch.object(release, "load_policy", return_value={"archiveSha256": expected}):
            snapshot = release.seal_original(self.original, self.archive, "v23")
        self.assertTrue((snapshot / "release-evidence/approvals").is_dir())
        (evidence / "extra-empty").mkdir()
        with self.assertRaisesRegex(release.VerificationError, "contents differ"):
            release.restore(self.original, self.archive, expected, self.root / "extra-empty")

    def test_invalid_original_does_not_write_inside_the_evidence(self):
        raw = self.original / "release-evidence"
        with self.assertRaisesRegex(release.VerificationError, "invalid original"):
            release.seal_original(raw, self.archive, "v23")
        self.assertFalse((raw / "originals").exists())
        with self.assertRaisesRegex(release.VerificationError, "Invalid original root"):
            release.run(self.root, "HEAD", raw, self.archive, raw / "wrong-output")
        self.assertFalse((raw / "wrong-output").exists())
        actual = self.root / "actual"
        raw.rename(actual)
        raw.symlink_to(actual, target_is_directory=True)
        with self.assertRaisesRegex(release.VerificationError, "overlaps"):
            release.run(self.root, "HEAD", self.original, self.archive, actual / "output")
        self.assertFalse((actual / "output").exists())

    def test_cli_refuses_a_snapshot_symlink_to_an_extracted_archive(self):
        restored = self.root / "restored"
        release.archived_files(self.archive, release.sha(self.archive), restored)
        snapshot = self.original / "originals/v23"
        snapshot.parent.mkdir()
        snapshot.symlink_to(restored, target_is_directory=True)
        out = self.root / "receipt"
        result = subprocess.run([sys.executable, "-B", release.__file__, "--version", "v23",
                                 "--original", str(snapshot), "--archive", str(self.archive), "--output", str(out)],
                                capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Invalid original root", result.stderr)
        self.assertFalse(out.exists())

    def test_substituted_evidence_is_rejected_even_with_the_same_bytes(self):
        expected = release.sha(self.archive)
        with patch.object(release, "load_policy", return_value={"archiveSha256": expected}):
            snapshot = release.seal_original(self.original, self.archive, "v23")
        identity, _ = release.originals.check_capture(snapshot, "v23", expected)
        other = self.root / "substituted"
        shutil.copytree(snapshot, other)
        with self.assertRaisesRegex(release.VerificationError, "replaced after capture"):
            release.restore(other, self.archive, expected, self.root / "restored", sealed=True, capture_id=identity,
                            original_copy=self.root / "private/release-evidence")

    def test_archive_is_extracted_from_the_verified_private_bytes(self):
        original_extract = release.extract
        expected = release.sha(self.archive)
        def replace_external_archive(stream, destination, evidence):
            self.archive.write_bytes(b"changed after verification")
            return original_extract(stream, destination, evidence)
        with patch.object(release, "extract", side_effect=replace_external_archive):
            self.assertEqual({"journal": release.sha(self.original / "release-evidence/journal")},
                             release.archived_files(self.archive, expected, self.root / "private-copy"))

    def test_source_digest_changes_for_product_and_pom_drift(self):
        for mod in ("karate-core", "karate-ext", "karate-agent"):
            (self.root / mod).mkdir()
            (self.root / mod / "pom.xml").write_text("<project/>")
        (self.root / "pom.xml").write_text("<project/>")
        original = release.product_digest(self.root)
        (self.root / "README.md").write_text("documentation")
        self.assertEqual(original, release.product_digest(self.root))
        main = self.root / "karate-ext/src/main/resources"
        main.mkdir(parents=True)
        (main / "example").write_text("published content")
        self.assertNotEqual(original, release.product_digest(self.root))
        (main / "example").unlink()
        (self.root / "karate-core/pom.xml").write_text("<project>changed</project>")
        self.assertNotEqual(original, release.product_digest(self.root))

    def test_false_green_or_stale_junit_is_rejected(self):
        out = self.root / "out"
        out.mkdir()
        xml = self.root / "karate-ext/target/surefire-reports" / ("TEST-" + release.LIVE + ".xml")
        xml.parent.mkdir(parents=True)
        xml.write_text("<old/>")
        with patch("subprocess.run") as run:
            run.return_value.returncode = 0
            self.assertEqual("FAIL", release.maven(self.root, out, "missing", [], release.LIVE)["status"])
            self.assertFalse(xml.exists())
            def skip(*args, **kwargs):
                xml.write_text(f'<testsuite name="{release.LIVE}" tests="1" failures="0" errors="0" skipped="1">'
                               f'<testcase classname="{release.LIVE}" name="sealedV24EvidencePassesRelease"><skipped/></testcase></testsuite>')
                return run.return_value
            run.side_effect = skip
            self.assertEqual("FAIL", release.maven(self.root, out, "skipped", [], release.LIVE)["status"])

    def test_live_gate_requires_the_cases_for_the_selected_release(self):
        xml = self.root / "karate-ext/target/surefire-reports" / ("TEST-" + release.LIVE + ".xml")
        xml.parent.mkdir(parents=True)
        for selected in ("v23", "v24"):
            for reported in ("v23", "v24"):
                with self.subTest(selected=selected, reported=reported), patch("subprocess.run") as run:
                    def junit(cmd, **kwargs):
                        self.assertIn("-o", cmd)
                        xml.write_text(f'<testsuite name="{release.LIVE}" tests="1" failures="0" errors="0" skipped="0">'
                                       f'<testcase classname="{release.LIVE}" name="sealed{reported.upper()}EvidencePassesRelease"/>'
                                       '</testsuite>')
                        return run.return_value
                    run.return_value.returncode = 0
                    run.side_effect = junit
                    result = release.maven(self.root, self.root, selected + reported, [], release.LIVE, version=selected)
                    self.assertEqual("PASS" if selected == reported else "FAIL", result["status"])

    def test_only_a_complete_native_application_failure_is_diagnostic(self):
        xml = self.root / "gate.xml"
        message = ("v24 LIVE release gate rejected evidence: operation=full-independent-v24, "
                   "status=FAIL, liveAcceptance=FAIL, complete=true, reason=APPLICATION_VIOLATION")
        def write(message):
            xml.write_text(f'<testsuite name="{release.LIVE}" tests="1" failures="1" errors="0" skipped="0">'
                           f'<testcase name="sealedV24EvidencePassesRelease" classname="{release.LIVE}">'
                           f'<failure type="java.lang.AssertionError" message="{message}"/></testcase></testsuite>')
        write(message)
        self.assertTrue(release.application_failure_report(xml, "v24"))
        self.assertFalse(release.application_failure_report(xml, "v23"))
        write(message.replace("complete=true", "complete=false"))
        self.assertFalse(release.application_failure_report(xml, "v24"))

    def test_default_policy_never_falls_back_to_a_sealed_v23(self):
        legacy = release.load_policy("v23")
        tools_dir = self.root / "tools"
        tools_dir.mkdir()
        (tools_dir / "test-flow-release-v23.json").write_text(json.dumps(legacy))
        with patch.object(release, "ROOT", self.root):
            self.assertEqual(legacy, release.load_policy("v23"))
            with self.assertRaisesRegex(FileNotFoundError, "test-flow-release-v24.json"):
                release.load_policy()
            policy = tools_dir / "test-flow-release-v24.json"
            policy.write_text(json.dumps(legacy))
            with self.assertRaisesRegex(release.VerificationError, "full-independent-v24"):
                release.load_policy()
            candidate = dict(operation="full-independent-v24", referenceCommit="1" * 40,
                             archiveSha256="2" * 64, productInputsSha256="3" * 64)
            policy.write_text(json.dumps(candidate))
            self.assertEqual(candidate, release.load_policy())
            for field in ("archiveSha256", "productInputsSha256", "referenceCommit"):
                with self.subTest(field=field), self.assertRaisesRegex(release.VerificationError, field):
                    release.validate_policy({**candidate, field: "pending"}, "v24")

    def release_fixture(self, version):
        journal = self.original / f"release-evidence/full-independent-{version}/journal.jsonl"
        journal.parent.mkdir()
        journal.write_text(f"fixture journal for {version}")
        with tarfile.open(self.archive, "w:gz") as tar:
            tar.add(journal.parent.parent, arcname="release-evidence")
        policy = {"operation": journal.parent.name, "referenceCommit": "1" * 40,
                  "archiveSha256": release.sha(self.archive), "productInputsSha256": "2" * 64}
        def checkout(repo, revision, dest, temp):
            pin = dest / "karate-ext/src/test/resources/test-flow-behaviors" / f"{version}-journal.sha256"
            pin.parent.mkdir(parents=True)
            pin.write_text(release.sha(journal) + "\n")
            (dest / "pom.xml").write_text("<project><version>1</version></project>")
            package = dest / "karate-agent/target/karate-agent-1.jar"
            package.parent.mkdir(parents=True)
            package.write_text("artifact")
            return policy["referenceCommit"]
        return journal, policy, checkout

    def test_symlinked_tmpdir_accepts_only_the_physical_build_path(self):
        real = self.root.resolve() / "physical tmp"
        real.mkdir()
        alias = self.root / "tmp alias"
        alias.symlink_to(real, target_is_directory=True)
        _, policy, checkout = self.release_fixture("v24")

        for reported_root, expected in ((real, "PASS"), (alias, "FAIL")):
            def maven_command(cmd, *, cwd, **kwargs):
                if "-Dtest=DistributionContractTest" in cmd:
                    jar = (cwd / "karate-agent/target/karate-agent-1.jar").resolve(strict=True)
                    reported = reported_root / jar.relative_to(real)
                    self.assertTrue(reported.samefile(jar))
                    marker = f"Actual shaded agent: {reported}; bytes={jar.stat().st_size}; sha256={release.sha(jar)}"
                    names = release.REQUIRED_CASES[release.DISTRIBUTION]
                    suite = ET.Element("testsuite", name=release.DISTRIBUTION, tests=str(len(names)),
                                       failures="0", errors="0", skipped="0")
                    for name in names:
                        case = ET.SubElement(suite, "testcase", name=name, classname=release.DISTRIBUTION)
                        ET.SubElement(case, "system-out").text = marker
                    xml = cwd / "karate-ext/target/surefire-reports" / f"TEST-{release.DISTRIBUTION}.xml"
                    xml.parent.mkdir(parents=True)
                    ET.ElementTree(suite).write(xml)
                return subprocess.CompletedProcess(cmd, 0)

            with self.subTest(reported=reported_root), patch.dict(os.environ, TMPDIR=str(alias)), \
                 patch.object(tempfile, "tempdir", None), patch("subprocess.run", side_effect=maven_command), \
                 patch.object(release, "checkout_revision", side_effect=checkout) as snapshots, \
                 patch.object(release, "product_digest", return_value=policy["productInputsSha256"]):
                self.assertEqual(str(alias), tempfile.gettempdir())
                receipt = release.run(self.root, "HEAD", self.original, self.archive, self.root / expected, policy)
                distribution = receipt["checks"]["distribution"]
                self.assertEqual(expected, distribution["status"], distribution)
                for call in snapshots.call_args_list:
                    self.assertTrue(call.args[2].is_relative_to(real), call.args[2])
                if reported_root == alias:
                    self.assertIn("differs from the packaged JAR", distribution["error"])

    def test_both_live_gates_execute_and_failure_leaves_no_delivery_jar(self):
        out = self.root / "delivery"
        _, policy, checkout = self.release_fixture("v24")
        def maven(repo, output, name, args, *extras, **kwargs):
            return {"status": "FAIL" if name == "original" else "PASS"}
        with patch.object(release, "checkout_revision", side_effect=checkout), \
             patch.object(release, "product_digest", return_value=policy["productInputsSha256"]), \
             patch.object(release, "maven", side_effect=maven):
            receipt = release.run(self.root, "HEAD", self.original, self.archive, out, policy)
        self.assertEqual("FAIL", receipt["status"])
        self.assertEqual("PASS", receipt["checks"]["restored"]["status"])
        self.assertEqual("NOT_RUN", receipt["checks"]["history"]["status"])
        self.assertFalse((out / receipt["artifact"]["name"]).exists())
        self.assertEqual(receipt, json.loads((out / "delivery.json").read_text()))

    def test_v24_release_stops_before_maven_with_only_the_v23_pin_and_archive(self):
        _, legacy, checkout = self.release_fixture("v23")
        policy = {**legacy, "operation": "full-independent-v24"}
        with patch.object(release, "checkout_revision", side_effect=checkout), \
             patch.object(release, "product_digest", return_value=policy["productInputsSha256"]), \
             patch.object(release, "maven") as maven:
            receipt = release.run(self.root, "HEAD", self.original, self.archive, self.root / "delivery", policy)
        self.assertEqual("FAIL", receipt["status"])
        self.assertEqual("FAIL", receipt["checks"]["restore"]["status"])
        self.assertIn("v24-journal.sha256", receipt["error"])
        maven.assert_not_called()

    def test_complete_failure_diagnostic_never_publishes_the_jar(self):
        _, policy, checkout = self.release_fixture("v24")
        out = self.root / "rejected"
        def maven(repo, output, name, *args, **kwargs):
            if name in ("original", "restored"):
                return {"status": "FAIL", "reason": "APPLICATION_VIOLATION"}
            return {"status": "PASS"}
        def diagnostic(root, destination, **options):
            self.assertEqual("FAIL", options["expected_live_acceptance"])
            destination.write_text('{"targetLiveAcceptance":"FAIL"}')
        with patch.object(release, "checkout_revision", side_effect=checkout), \
             patch.object(release, "product_digest", return_value=policy["productInputsSha256"]), \
             patch.object(release, "maven", side_effect=maven), \
             patch.object(release.history, "write_history", side_effect=diagnostic):
            receipt = release.run(self.root, "HEAD", self.original, self.archive, out, policy)
        self.assertEqual("FAIL", receipt["status"])
        self.assertEqual(release.sha(out / "comparison-history.json"), receipt["comparisonHistory"]["sha256"])
        self.assertFalse((out / receipt["artifact"]["name"]).exists())

    def test_each_release_uses_its_checkout_pin_and_original_for_history(self):
        for version in ("v23", "v24"):
            out = self.root / version
            journal, policy, checkout = self.release_fixture(version)
            def write_history(original, destination, **selection):
                self.assertEqual(maven.call_args.args[0].parent / "original", original)
                self.assertEqual(release.sha(journal), release.sha(original / journal.relative_to(self.original)))
                self.assertEqual(version, selection["version"])
                self.assertEqual(release.sha(journal), selection["journal_sha256"])
                self.assertEqual("PASS", selection["expected_live_acceptance"])
                self.assertEqual(maven.call_args.args[0] / release.history.ORACLE_PATH, selection["oracle_path"])
                destination.write_text("{}")
            with self.subTest(version=version), patch.object(release, "checkout_revision", side_effect=checkout), \
                 patch.object(release, "load_policy", return_value=policy), \
                 patch.object(release, "product_digest", return_value=policy["productInputsSha256"]), \
                 patch.object(release, "maven", return_value={"status": "PASS"}) as maven, \
                 patch.object(release.history, "write_history", side_effect=write_history) as history:
                release.seal_original(self.original, self.archive, version)
                selection = {"version": "v23"} if version == "v23" else {}
                receipt = release.run(self.root, "HEAD", self.original, self.archive, out, policy, **selection)
            self.assertEqual("PASS", receipt["status"], receipt.get("error"))
            self.assertEqual(["original", "restored"], [c.args[2] for c in maven.call_args_list[-2:]])
            self.assertEqual([version, version], [c.kwargs["version"] for c in maven.call_args_list[-2:]])
            history.assert_called_once()
            self.assertEqual(receipt["artifact"]["sha256"], release.sha(out / receipt["artifact"]["name"]))

    def test_only_matching_clean_builds_of_the_resolved_commit_allow_delivery(self):
        _, policy, checkout = self.release_fixture("v24")
        for scenario in ("match", "same-size-different-bytes", "missing-jar", "failed-build"):
            out = self.root / scenario
            builds = {}
            def maven(worktree, output, name, args, *extra, **kwargs):
                if name in ("package", "rebuild"):
                    builds[name] = (worktree, tuple(args))
                if name == "rebuild":
                    jar = worktree / "karate-agent/target/karate-agent-1.jar"
                    if scenario == "same-size-different-bytes":
                        jar.write_bytes(b"changed!")
                    elif scenario == "missing-jar":
                        jar.unlink()
                    elif scenario == "failed-build":
                        return {"status": "FAIL", "exit": 1}
                return {"status": "PASS", "exit": 0}
            with self.subTest(scenario=scenario), patch.object(release, "checkout_revision", side_effect=checkout) as snapshots, \
                 patch.object(release, "product_digest", return_value=policy["productInputsSha256"]), \
                 patch.object(release, "maven", side_effect=maven), \
                 patch.object(release.history, "write_history", side_effect=lambda _, path, **kw: path.write_text("{}")):
                receipt = release.run(self.root, "HEAD", self.original, self.archive, out, policy)
                self.assertEqual(["HEAD", receipt["commit"]], [call.args[1] for call in snapshots.call_args_list])
                self.assertNotEqual(builds["package"][0], builds["rebuild"][0])
                self.assertEqual(builds["package"][1], builds["rebuild"][1])
                self.assertEqual(("clean", "package"), builds["rebuild"][1][-2:])
                rebuilt = receipt["checks"]["reproducibility"]
                expected_status = "PASS" if scenario == "match" else "FAIL"
                self.assertEqual(expected_status, rebuilt["status"])
                self.assertEqual(expected_status, receipt["status"])
                self.assertEqual(scenario == "match", (out / receipt["artifact"]["name"]).exists())
                if scenario in ("match", "same-size-different-bytes"):
                    self.assertEqual(receipt["artifact"]["bytes"], rebuilt["bytes"])
                    self.assertEqual(scenario == "match", receipt["artifact"]["sha256"] == rebuilt["sha256"])


if __name__ == "__main__":
    unittest.main()
