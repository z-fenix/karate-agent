#!/usr/bin/env python3
"""Verify a committed TestFlow candidate offline. The default release is v24.

An operator seals tools/test-flow-release-VERSION.json after a successful run.
It contains operation (full-independent-VERSION), referenceCommit (full Git
commit ID), productInputsSha256 (product_digest of the accepted clean checkout)
and archiveSha256 (SHA-256 of the sealed archive). Both digests are lowercase hex.
"""
import argparse
import errno
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
from datetime import datetime, timezone
from xml.etree import ElementTree

if __package__:
    from . import test_flow_history as history, test_flow_originals as originals
else:
    import test_flow_history as history
    import test_flow_originals as originals

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_VERSION = "v24"
DISTRIBUTION = "io.karatelabs.ext.testflow.release.DistributionContractTest"
PACKAGED_EXPORT_CASE = "packagedExportPreservesCompletedFlowReport"
SHADED_AGENT_PREFIX = "Actual shaded agent:"
SHADED_AGENT_MARKER = re.compile(
    SHADED_AGENT_PREFIX + r" (?P<path>[^\r\n]+); bytes=(?P<bytes>0|[1-9][0-9]*); sha256=(?P<sha256>[a-f0-9]{64})")
LIVE = "io.karatelabs.ext.testflow.skills.LiveReleaseGateIT"
LIVE_CASES = {"v23": "sealedV23EvidencePassesRelease", "v24": "sealedV24EvidencePassesRelease"}
PRODUCT_MODULES = ("karate-core", "karate-ext", "karate-agent")
PACKAGE_ARGS = ("-pl", "karate-agent", "-am", "-DskipTests", "clean", "package")
REQUIRED_CASES = {
    DISTRIBUTION: {"packagedClasspathContainsAllQaResources", "packagedServiceLoaderInstantiatesTheTestFlowCommand",
                   "launchedJarOffersAllRequiredOperationsWithoutStartingAFlow", "missingViewerFixtureIsRejectedByTheSameResourceContract",
                   "missingServiceDescriptorFixtureIsRejected", "descriptorWithMissingProviderClassCannotUseMavenClasspath",
                   "originalUnshadedJarIsNotAcceptedAsTheDistribution", PACKAGED_EXPORT_CASE},
}


VerificationError = originals.VerificationError
require = originals.require


def validate_policy(policy, version):
    require(version in history.VERSIONS, f"Unsupported release version: {version}")
    require(isinstance(policy, dict) and policy.get("operation") == f"full-independent-{version}",
            f"Policy must select full-independent-{version}")
    for field, length in (("referenceCommit", 40), ("productInputsSha256", 64), ("archiveSha256", 64)):
        value = policy.get(field)
        require(isinstance(value, str) and re.fullmatch(f"[0-9a-f]{{{length}}}", value),
                f"Invalid {version} policy field: {field}")


def load_policy(version=DEFAULT_VERSION):
    """Read only the policy for the requested release."""
    require(version in history.VERSIONS, f"Unsupported release version: {version}")
    policy = json.loads((ROOT / "tools" / f"test-flow-release-{version}.json").read_bytes())
    validate_policy(policy, version)
    return policy


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def manifest(root):
    require(root.is_dir() and not root.is_symlink(), f"Invalid directory: {root}")
    result = {}
    for path in root.rglob("*"):
        require(not path.is_symlink() and (path.is_file() or path.is_dir()), f"Unexpected file: {path}")
        if path.is_file():
            result[path.relative_to(root).as_posix()] = sha(path)
    return result


def product_digest(checkout):
    """Fingerprint the tracked Maven build configuration and product bytes in the clean checkout."""
    inputs = {"pom.xml": sha(checkout / "pom.xml")}
    for module in PRODUCT_MODULES:
        pom = checkout / module / "pom.xml"
        inputs[pom.relative_to(checkout).as_posix()] = sha(pom)
        main = pom.parent / "src/main"
        if main.is_dir():
            inputs.update({(main / rel).relative_to(checkout).as_posix(): h for rel, h in manifest(main).items()})
    if (checkout / ".mvn").is_dir():
        inputs.update({".mvn/" + rel: h for rel, h in manifest(checkout / ".mvn").items()})
    canonical = json.dumps(inputs, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    return hashlib.sha256(canonical.encode()).hexdigest()


def extract(stream, destination, evidence=False):
    destination.mkdir(mode=0o700)
    seen = set()
    with tarfile.open(fileobj=stream, mode="r:*") as tar:
        for entry in tar:
            path = Path(entry.name)
            require(path.parts and not path.is_absolute() and ".." not in path.parts and path not in seen
                    and (entry.isdir() or entry.isfile()), f"Unexpected archive entry: {entry.name}")
            require(not evidence or path.parts[0] == "release-evidence", f"Unexpected evidence path: {entry.name}")
            seen.add(path)
            tar.extract(entry, destination, filter="data")


def archived_files(archive, expected, destination):
    with tempfile.TemporaryFile() as verified, archive.open("rb") as source:
        digest = hashlib.sha256()
        while block := source.read(1024 * 1024):
            digest.update(block)
            verified.write(block)
        require(digest.hexdigest() == expected, "Archive SHA-256 mismatch")
        verified.seek(0)
        extract(verified, destination, evidence=True)
    return originals.inventory(destination / "release-evidence")[0]


def restore(original, archive, expected, destination, *, sealed=False, capture_id=None, original_copy=None):
    copied = archived_files(archive, expected, destination)
    if original_copy:
        original_copy.mkdir(mode=0o700, parents=True)
    actual, source_id = originals.inventory(original / "release-evidence", readonly=sealed,
                                            copy_to=original_copy, members=copied)
    require(capture_id is None or source_id == capture_id, "Original evidence replaced after capture validation")
    require(copied and copied == actual, "Original and restored file sets or contents differ")
    if original_copy:
        require(originals.inventory(original_copy)[0] == copied, "Private original copy differs")
    return sum(value is not None for value in copied.values())


def seal_original(owner, archive, version, later_archive=None):
    """Copy original bytes into a versioned root. Its receipt stays outside the archived data."""
    owner = owner.absolute()
    expected_sha = load_policy(version)["archiveSha256"]
    raw = owner / "release-evidence"
    store = owner / "originals"
    destination = store / version
    require(raw.is_dir() and raw.resolve() == raw, "Missing or invalid original release-evidence directory")
    require(store.resolve() == store and not store.is_relative_to(raw), "Invalid originals directory")
    with tempfile.TemporaryDirectory() as tempdir:
        temp = Path(tempdir)
        expected = archived_files(archive, expected_sha, temp / "archive")
        require(any(value is not None for value in expected.values()), "Empty release archive")
        store.mkdir(mode=0o700, exist_ok=True)
        with originals.directory(owner) as fd:
            os.fsync(fd)
        if not os.path.lexists(destination):
            with tempfile.TemporaryDirectory(dir=store) as staging_dir:
                stage = Path(staging_dir)
                evidence = stage / "release-evidence"
                evidence.mkdir()
                actual, source_id = originals.inventory(raw, copy_to=evidence, members=expected)
                later_sha = None
                if actual != expected:
                    require(later_archive is not None, "Original and restored file sets or contents differ")
                    later_pins = {load_policy(v)["archiveSha256"] for v in history.VERSIONS
                                  if int(v[1:]) > int(version[1:])}
                    later_sha = sha(later_archive)
                    require(later_sha in later_pins, "Unrecognized later archive SHA-256")
                    require(actual == archived_files(later_archive, later_sha, temp / "later"),
                            "Current originals differ from the sealed later archive")
                top = {Path(n).parts[0] for n in expected}
                require({n: h for n, h in actual.items() if Path(n).parts[0] in top} == expected,
                        "Original release files differ within the historical snapshot")
                copied, evidence_id = originals.inventory(evidence)
                require(copied == expected, "Original bytes changed during capture")
                with originals.directory(stage) as fd:
                    proof = dict(schema="test-flow-original-v1", version=version, archiveSha256=expected_sha,
                                 sourceRoot=str(raw), sourceIdentity=source_id, evidenceIdentity=evidence_id,
                                 snapshotIdentity=originals.identity(fd), laterArchiveSha256=later_sha)
                (stage / originals.CAPTURE).write_text(json.dumps(proof, indent=2) + "\n")
                originals.seal_tree(stage)
                try:
                    stage.rename(destination)
                except OSError as error:
                    if error.errno not in (errno.ENOTEMPTY, errno.EEXIST):
                        raise
        originals.check_capture(destination, version, expected_sha)
        require(originals.inventory(destination / "release-evidence", readonly=True)[0] == expected,
                "Existing original snapshot differs")
        with originals.directory(store) as fd:
            os.fsync(fd)
    return destination


def checkout_revision(repo, revision, directory, temp):
    commit = subprocess.check_output(
        ["git", "rev-parse", "--verify", "--end-of-options", revision + "^{commit}"], cwd=repo, text=True).strip()
    with tempfile.TemporaryFile(dir=temp) as stream:
        subprocess.run(["git", "archive", "--format=tar", commit], cwd=repo, stdout=stream, check=True)
        stream.seek(0)
        extract(stream, directory)
    return commit


def application_failure_report(xml, version):
    """Recognize the native gate's complete application rejection, including its exact cohort."""
    try:
        suite = ElementTree.parse(xml).getroot()
    except (OSError, ElementTree.ParseError):
        return False
    expected = f"{version} LIVE release gate rejected evidence: operation=full-independent-{version}, " \
               "status=FAIL, liveAcceptance=FAIL, complete=true, reason=APPLICATION_VIOLATION"
    cases = suite.findall("testcase")
    if (suite.get("name") != LIVE or [suite.get(k) for k in ("tests", "failures", "errors", "skipped")] != ["1", "1", "0", "0"]
            or len(cases) != 1 or cases[0].get("name") != LIVE_CASES[version] or cases[0].get("classname") != LIVE):
        return False
    failures = cases[0].findall("failure")
    return (len(failures) == 1 and failures[0].get("type") == "java.lang.AssertionError"
            and failures[0].get("message") == expected and cases[0].find("error") is None
            and cases[0].find("skipped") is None)


def verify_rebuild(repo, commit, temp, output, relative_jar, artifact):
    checkout = temp / "rebuild"
    checkout_revision(repo, commit, checkout, temp)
    result = dict(maven(checkout, output, "rebuild", PACKAGE_ARGS))
    if result["status"] == "PASS":
        jar = checkout / relative_jar
        try:
            result.update(bytes=jar.stat().st_size, sha256=sha(jar))
        except OSError as error:
            result.update(status="FAIL", error=str(error))
        else:
            if result["sha256"] != artifact["sha256"] or result["bytes"] != artifact["bytes"]:
                result.update(status="FAIL", error="Independent clean build produced a different shaded JAR")
    return result


def distribution_attestations(tree, expected_jar):
    def marker_lines(value):
        return [line for line in value.splitlines()
                if line.lstrip().startswith(SHADED_AGENT_PREFIX) or SHADED_AGENT_MARKER.search(line)]

    required = REQUIRED_CASES[DISTRIBUTION]
    attestations = {}
    require(tree.tag == "testsuite", "Invalid distribution testsuite")
    for case in tree.iter("testcase"):
        name = case.get("name")
        if name not in required:
            continue
        require(name not in attestations, f"{name}: duplicate distribution testcase")
        lines = [line for node in case.findall("system-out") if len(node) == 0
                 for line in marker_lines(node.text or "")]
        require(len(lines) == 1, f"{name}: expected one shaded agent marker in testcase system-out")
        match = SHADED_AGENT_MARKER.fullmatch(lines[0])
        require(match and Path(match["path"]).is_absolute(), f"{name}: invalid shaded agent marker")
        actual = {"path": match["path"], "bytes": int(match["bytes"]), "sha256": match["sha256"]}
        require(actual == expected_jar, f"{name}: shaded agent differs from the packaged JAR")
        attestations[name] = actual

    # Every marker in the report must be one of the lines attributed above.
    markers = sum(len(marker_lines(value)) for value in tree.itertext())
    require(markers == len(attestations), "Unexpected shaded agent marker outside its testcase system-out")
    return attestations


def maven(checkout, output, name, args, suite=None, expected_jar=None, *, version=DEFAULT_VERSION):
    log = output / (name + ".log")
    if suite:
        xml = checkout / "karate-ext/target/surefire-reports" / ("TEST-" + suite + ".xml")
        xml.unlink(missing_ok=True)
    with log.open("xb") as dest:
        cmd = [os.environ.get("MVN", "mvn"), "-o", *args]
        try:
            rc = subprocess.run(cmd, cwd=checkout, stdout=dest, stderr=subprocess.STDOUT).returncode
        except OSError as error:
            return {"status": "FAIL", "error": str(error), "log": log.name}
    result = {"status": "PASS" if rc == 0 else "FAIL", "exit": rc, "log": log.name, "logSha256": sha(log)}
    if rc != 0 and suite == LIVE and application_failure_report(xml, version):
        result.update(reason="APPLICATION_VIOLATION", junitSha256=sha(xml))
        shutil.copyfile(xml, output / (name + ".xml"))
    if suite and rc == 0:
        try:
            tree = ElementTree.parse(xml).getroot()
            cases = tree.findall("testcase")
            count = int(tree.attrib["tests"])
            required_cases = {LIVE_CASES[version]} if suite == LIVE else REQUIRED_CASES[suite]
            require(required_cases <= {c.get("name") for c in cases}
                    and len(cases) == count and tree.get("name") == suite
                    and all(int(tree.attrib[k]) == 0 for k in ("failures", "errors", "skipped"))
                    and all(c.get("classname") == suite and all(c.find(tag) is None for tag in ("failure","error","skipped")) for c in cases),
                    f"{suite}: missing, failed or skipped tests")
            if suite == DISTRIBUTION:
                result["caseArtifacts"] = distribution_attestations(tree, expected_jar)
            result.update(tests=count, junitSha256=sha(xml))
            shutil.copyfile(xml, output / (name + ".xml"))
        except (OSError, ElementTree.ParseError, KeyError, ValueError, VerificationError) as err:
            result.update(status="FAIL", error=str(err))
    return result


def run(repo, revision, original, archive, output, policy=None, *, version=DEFAULT_VERSION):
    """Build and verify one version. Without an explicit policy, use its sealed release file."""
    if policy is None:
        policy = load_policy(version)
    else:
        validate_policy(policy, version)
    original = original.absolute()
    require(original.resolve(strict=True) == original and original.name != "release-evidence",
            "Invalid original root; select the directory containing release-evidence")
    owner = original.parent.parent if original.parent.name == "originals" else original
    protected = (owner / "release-evidence", owner / "originals")
    require(all(not output.resolve().is_relative_to(p.resolve()) and p.resolve() == p for p in protected),
            "Receipt directory overlaps sealed evidence or invalid evidence root")
    snapshot = owner / "originals" / version
    sealed = os.path.lexists(snapshot) or original.parent.name == "originals"
    capture_id = capture_sha = None
    if sealed:
        require(original in (owner, snapshot), "Original snapshot belongs to a different release")
        capture_id, capture_sha = originals.check_capture(snapshot, version, policy["archiveSha256"])
        original = snapshot
    require((original / "release-evidence").is_dir(), "Missing release-evidence in original root")
    output.mkdir(mode=0o700, parents=True, exist_ok=False)
    checks = {k: {"status": "NOT_RUN"} for k in ("source", "restore", "package", "reproducibility", "distribution",
                                                 "original", "restored", "history")}
    receipt = {"status": "FAIL", "checks": checks, "operation": policy["operation"],
               "verifierSha256": sha(Path(__file__)), "releasePolicy": policy, "originalRoot": str(original)}
    try:
        with tempfile.TemporaryDirectory(prefix="test-flow-release-") as tempdir:
            temp = Path(tempdir).resolve(strict=True)
            checkout, restored = temp / "checkout", temp / "restored"
            receipt["commit"] = checkout_revision(repo, revision, checkout, temp)
            actual = product_digest(checkout)
            checks["source"] = {"status": "PASS" if actual == policy["productInputsSha256"] else "FAIL",
                                "sha256": actual, "expected": policy["productInputsSha256"],
                                "referenceCommit": policy["referenceCommit"]}
            if checks["source"]["status"] == "FAIL":
                paths = ["pom.xml", ".mvn", *(f"{m}/{p}" for m in PRODUCT_MODULES for p in ("pom.xml", "src/main"))]
                diff = subprocess.run(["git", "diff", "--name-only", "-z", policy["referenceCommit"], receipt["commit"], "--", *paths],
                                      cwd=repo, capture_output=True)
                if diff.returncode == 0:
                    checks["source"]["changedPaths"] = [os.fsdecode(p) for p in diff.stdout.split(b"\0") if p]
            checks["restore"] = {"status": "FAIL"}
            # Native readers resolve paths by name. Hand them only the bytes read through the
            # captured directory descriptor, isolated from renames in the operator's store.
            gate_original = temp / "original" if sealed else original
            count = restore(original, archive, policy["archiveSha256"], restored, sealed=sealed, capture_id=capture_id,
                            original_copy=gate_original / "release-evidence" if sealed else None)
            receipt["archiveSha256"] = policy["archiveSha256"]
            cohort = Path("release-evidence") / policy["operation"]
            pin = (checkout / history.journal_pin_path(version)).read_text().strip()
            journal = sha(restored / cohort / "journal.jsonl")
            require(pin == journal == sha(gate_original / cohort / "journal.jsonl"),
                    "Stored LIVE journal differs from the selected commit's release pin")
            receipt["liveJournalSha256"] = journal
            checks["restore"] = {"status": "PASS", "verifiedFiles": count}
            if sealed:
                checks["restore"]["originalCaptureSha256"] = capture_sha
            checks["package"] = maven(checkout, output, "package", PACKAGE_ARGS)
            options = ["-pl", "karate-ext", "-am", "-Dsurefire.failIfNoSpecifiedTests=false"]
            if checks["package"]["status"] == "PASS":
                reactor_version = ElementTree.parse(checkout / "pom.xml").getroot().findtext("{*}version")
                require(reactor_version and re.fullmatch(r"[\w.-]+", reactor_version), "Invalid reactor version")
                jar = checkout / "karate-agent/target" / f"karate-agent-{reactor_version}.jar"
                jar_hash = sha(jar)
                receipt["artifact"] = {"name": jar.name, "bytes": jar.stat().st_size, "sha256": jar_hash}
                checks["reproducibility"] = {"status": "FAIL"}
                checks["reproducibility"] = verify_rebuild(repo, receipt["commit"], temp, output,
                                                           jar.relative_to(checkout), receipt["artifact"])
                checks["distribution"] = maven(checkout, output, "distribution", [*options, "-Dtest=DistributionContractTest", "test"],
                    DISTRIBUTION, {"path": str(jar), "bytes": receipt["artifact"]["bytes"], "sha256": jar_hash})
            for name, evidence in (("original", gate_original), ("restored", restored)):
                checks[name] = maven(checkout, output, name, [*options, "-Ptest-flow-release", "-Dtest=LiveReleaseGateTest",
                    "-Dtest.flow.skill.evidenceRoot=" + str(evidence.resolve()), "verify"],
                    LIVE, version=version)
            gates = (checks["original"], checks["restored"])
            complete_failure = all(gate["status"] == "FAIL" and gate.get("reason") == "APPLICATION_VIOLATION" for gate in gates)
            if all(gate["status"] == "PASS" for gate in gates) or complete_failure:
                sidecar = output / "comparison-history.json"
                checks["history"] = {"status": "FAIL"}
                history.write_history(gate_original, sidecar, version=version, journal_sha256=pin,
                                      oracle_path=checkout / history.ORACLE_PATH,
                                      expected_live_acceptance="FAIL" if complete_failure else "PASS")
                receipt["comparisonHistory"] = {"path": sidecar.name, "sha256": sha(sidecar)}
                checks["history"] = {"status": "PASS", **receipt["comparisonHistory"]}
            require(all(v["status"] == "PASS" for v in checks.values()), "Release checks failed: " +
                    ", ".join(k for k, v in checks.items() if v["status"] != "PASS"))
            if sealed:
                require(originals.check_capture(original, version, policy["archiveSha256"]) == (capture_id, capture_sha),
                        "Original capture changed during verification")
            with tempfile.NamedTemporaryFile(dir=output, delete=False) as staged:
                target = Path(staged.name)
            try:
                shutil.copyfile(jar, target)
                require(sha(target) == jar_hash, "Delivered JAR differs from the tested artifact")
                target.replace(output / jar.name)
            finally:
                target.unlink(missing_ok=True)
            receipt["status"] = "PASS"
    except (VerificationError, OSError, ValueError, KeyError, subprocess.SubprocessError, tarfile.TarError, ElementTree.ParseError) as err:
        receipt["error"] = str(err)
    finally:
        receipt["recordedAt"] = datetime.now(timezone.utc).isoformat()
        path = output / "delivery.json"
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
        tmp.replace(path)
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", nargs="?", choices=("verify", "seal-original"), default="verify")
    parser.add_argument("--version", choices=history.VERSIONS, default=DEFAULT_VERSION, help="Release policy (default: v24)")
    parser.add_argument("--original", type=Path, required=True, help="Root containing the original release-evidence directory")
    parser.add_argument("--archive", type=Path, required=True, help="Sealed local archive")
    parser.add_argument("--output", type=Path, help="New private directory for receipt, logs and accepted JAR")
    parser.add_argument("--later-archive", type=Path, help="Pinned later archive documenting store growth during historical capture")
    parser.add_argument("--revision", default="HEAD", help="Git revision to build in a fresh directory")
    args = parser.parse_args()
    try:
        if args.action == "seal-original":
            if args.output is not None:
                parser.error("seal-original uses ORIGINAL/originals/VERSION")
            print(seal_original(args.original.absolute(), args.archive, args.version, args.later_archive))
            return 0
        if args.output is None or args.later_archive is not None:
            parser.error("verify requires --output; --later-archive applies only to seal-original")
        receipt = run(ROOT, args.revision, args.original.absolute(), args.archive.resolve(), args.output.resolve(), version=args.version)
    except (OSError, ValueError, VerificationError) as err:
        parser.exit(1, str(err) + "\n")
    print(receipt["status"], args.output / "delivery.json", receipt.get("error", ""))
    return 0 if receipt["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
