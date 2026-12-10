#!/usr/bin/env python3
"""Verify a committed TestFlow candidate offline. The default release is v24.

An operator seals tools/test-flow-release-VERSION.json after a successful run.
It contains operation (full-independent-VERSION), referenceCommit (full Git
commit ID), productInputsSha256 (product_digest of the accepted clean checkout)
and archiveSha256 (SHA-256 of the sealed archive). Both digests are lowercase hex.
"""
import argparse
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
    from . import test_flow_history as history
else:
    import test_flow_history as history

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_VERSION = "v24"
DISTRIBUTION = "io.karatelabs.ext.testflow.release.DistributionContractTest"
LIVE = "io.karatelabs.ext.testflow.skills.LiveReleaseGateIT"
LIVE_CASES = {"v23": "sealedV23EvidencePassesRelease", "v24": "sealedV24EvidencePassesRelease"}
PRODUCT_MODULES = ("karate-core", "karate-ext", "karate-agent")
REQUIRED_CASES = {
    DISTRIBUTION: {"packagedClasspathContainsAllQaResources", "packagedServiceLoaderInstantiatesTheTestFlowCommand",
                   "launchedJarOffersAllRequiredOperationsWithoutStartingAFlow", "missingViewerFixtureIsRejectedByTheSameResourceContract",
                   "missingServiceDescriptorFixtureIsRejected", "descriptorWithMissingProviderClassCannotUseMavenClasspath",
                   "originalUnshadedJarIsNotAcceptedAsTheDistribution"},
}


class VerificationError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise VerificationError(message)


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


def restore(original, archive, expected, destination):
    with archive.open("rb") as source:
        require(hashlib.file_digest(source, "sha256").hexdigest() == expected, "Archive SHA-256 mismatch")
        source.seek(0)
        extract(source, destination, evidence=True)
    copied = manifest(destination / "release-evidence")
    require(copied and copied == manifest(original / "release-evidence"), "Original and restored file sets or contents differ")
    return len(copied)


def checkout_revision(repo, revision, directory, temp):
    commit = subprocess.check_output(
        ["git", "rev-parse", "--verify", "--end-of-options", revision + "^{commit}"], cwd=repo, text=True).strip()
    with tempfile.TemporaryFile(dir=temp) as stream:
        subprocess.run(["git", "archive", "--format=tar", commit], cwd=repo, stdout=stream, check=True)
        stream.seek(0)
        extract(stream, directory)
    return commit


def maven(checkout, output, name, args, suite=None, jar_digest=None, *, version=DEFAULT_VERSION):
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
            if jar_digest:
                hashes = re.findall(r"Actual shaded agent: [^\r\n]+; bytes=\d+; sha256=([a-f0-9]{64})",
                                    "\n".join(node.text or "" for node in tree.iter("system-out")))
                require(hashes and set(hashes) == {jar_digest}, "Distribution contract inspected a different JAR")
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
    require(not output.resolve().is_relative_to(original.resolve() / "release-evidence"), "Receipt directory overlaps sealed evidence")
    output.mkdir(mode=0o700, parents=True, exist_ok=False)
    checks = {k: {"status": "NOT_RUN"} for k in ("source", "restore", "package", "distribution", "original", "restored", "history")}
    receipt = {"status": "FAIL", "checks": checks, "operation": policy["operation"],
               "verifierSha256": sha(Path(__file__)), "releasePolicy": policy}
    try:
        with tempfile.TemporaryDirectory(prefix="test-flow-release-") as tempdir:
            temp = Path(tempdir)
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
            receipt["archiveSha256"] = sha(archive)
            count = restore(original, archive, policy["archiveSha256"], restored)
            cohort = Path("release-evidence") / policy["operation"]
            pin = (checkout / history.journal_pin_path(version)).read_text().strip()
            journal = sha(restored / cohort / "journal.jsonl")
            require(pin == journal == sha(original / cohort / "journal.jsonl"),
                    "Stored LIVE journal differs from the selected commit's release pin")
            receipt["liveJournalSha256"] = journal
            checks["restore"] = {"status": "PASS", "verifiedFiles": count}
            checks["package"] = maven(checkout, output, "package", ["-pl", "karate-agent", "-am", "-DskipTests", "package"])
            options = ["-pl", "karate-ext", "-am", "-Dsurefire.failIfNoSpecifiedTests=false"]
            if checks["package"]["status"] == "PASS":
                reactor_version = ElementTree.parse(checkout / "pom.xml").getroot().findtext("{*}version")
                require(reactor_version and re.fullmatch(r"[\w.-]+", reactor_version), "Invalid reactor version")
                jar = checkout / "karate-agent/target" / f"karate-agent-{reactor_version}.jar"
                jar_hash = sha(jar)
                receipt["artifact"] = {"name": jar.name, "bytes": jar.stat().st_size, "sha256": jar_hash}
                checks["distribution"] = maven(checkout, output, "distribution", [*options, "-Dtest=DistributionContractTest", "test"],
                    DISTRIBUTION, jar_hash)
            for name, evidence in (("original", original), ("restored", restored)):
                checks[name] = maven(checkout, output, name, [*options, "-Ptest-flow-release", "-Dtest=LiveReleaseGateTest",
                    "-Dtest.flow.skill.evidenceRoot=" + str(evidence.resolve()), "verify"],
                    LIVE, version=version)
            if all(checks[name]["status"] == "PASS" for name in ("original", "restored")):
                sidecar = output / "comparison-history.json"
                checks["history"] = {"status": "FAIL"}
                history.write_history(original, sidecar, version=version, journal_sha256=pin)
                receipt["comparisonHistory"] = {"path": sidecar.name, "sha256": sha(sidecar)}
                checks["history"] = {"status": "PASS", **receipt["comparisonHistory"]}
            require(all(v["status"] == "PASS" for v in checks.values()), "Release checks failed: " +
                    ", ".join(k for k, v in checks.items() if v["status"] != "PASS"))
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
    parser.add_argument("--version", choices=history.VERSIONS, default=DEFAULT_VERSION, help="Release policy (default: v24)")
    parser.add_argument("--original", type=Path, required=True, help="Root containing the original release-evidence directory")
    parser.add_argument("--archive", type=Path, required=True, help="Sealed local archive")
    parser.add_argument("--output", type=Path, required=True, help="New private directory for receipt, logs and accepted JAR")
    parser.add_argument("--revision", default="HEAD", help="Git revision to build in a fresh directory")
    args = parser.parse_args()
    try:
        receipt = run(ROOT, args.revision, args.original.resolve(), args.archive.resolve(), args.output.resolve(), version=args.version)
    except (OSError, ValueError, VerificationError) as err:
        parser.exit(1, str(err) + "\n")
    print(receipt["status"], args.output / "delivery.json", receipt.get("error", ""))
    return 0 if receipt["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
