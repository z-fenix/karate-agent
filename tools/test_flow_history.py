"""Offline comparison/stability sidecar for sealed TestFlow releases.

write_history(evidence_root, destination) preserves the v17-v23 report. Select
version="v24" to include the next sample and monthly counts by UTC completion
time. The target journal pin and its lineage authenticate the older journals.
Only COMPLETE records and their ordered, settled wire requests can
contribute a sample. Mutable summaries, uncommitted files and other cohorts are
outside the input graph. Missing or damaged bound inputs raise an exception.

For each target scenario and mode, counts include the target once. Identity includes the
provider endpoint, protocol, model, request profile, scenario, oracle and the
digests of every serialized request body (including any image and prior turns).
passDelta is application PASS (1 or 0) minus baseline PASS for this one pair.
These are descriptive observations. The original grade and legacy comparison
fields remain separately identified. Release orchestration runs its native
gates independently before calling this module.
"""

import argparse
import base64
import hashlib
import json
import re
import tempfile
from datetime import datetime, timezone
from pathlib import Path


V23_JOURNAL = "35958960519c72a8c689490c7768b4bfe6e4e1ff32957a8d48777fee073b03b7"
VERSIONS = ("v23", "v24")
# Interrupted journals have no terminal event binding their sibling claim.
PREFIX_CLAIMS = {
    "full-independent-v21": "34e38a83d79a844668b1adf4b2146743ef0ac8d80e00aea3742d31b4e8c76043",
    "full-independent-v22": "bbcb36252daa10ee07e9dfcad881bb5bfa0d2271239ce67b518dcdd44ac2ca00",
}
ARTIFACT_LIMIT = 2 * 1024 * 1024


def _sha(data):
    return hashlib.sha256(data).hexdigest()


def _require(condition, message):
    if not condition:
        raise ValueError(message)


def journal_pin_path(version):
    _require(version in VERSIONS, f"unsupported release version: {version}")
    return Path("karate-ext/src/test/resources/test-flow-behaviors") / f"{version}-journal.sha256"


def _read(path, digest):
    # All descendant paths come from already pinned bytes. Refuse links even
    # when they resolve to a file with the expected contents.
    _require(path.resolve(strict=True) == path and path.is_file(), f"invalid evidence path: {path}")
    with path.open("rb") as source:
        data = source.read(ARTIFACT_LIMIT + 1)
    _require(len(data) <= ARTIFACT_LIMIT and _sha(data) == digest, f"evidence digest mismatch: {path}")
    return data


def _request_bytes(body):
    # Json.of(body).toString() in these cohorts uses json-smart's compact wire
    # serialization. Object insertion order, uppercase escapes and UTF-8 matter.
    compact = json.dumps(body, ensure_ascii=False, separators=(",", ":"))
    escaped = re.sub(r"[\u007f-\u009f\u2000-\u20ff]", lambda m: "\\u%04X" % ord(m[0]), compact)
    return escaped.encode("utf-8")


def _check_receipt(directory, identity, reserved, settled):
    path = directory / settled["receiptPath"]
    receipt = json.loads(_read(path, settled["receiptDigest"]))
    slot = reserved["slot"]
    body = _request_bytes(receipt["request"])
    digest = _sha(body)
    _require(
        receipt["ordinal"] == reserved["ordinal"] == settled["ordinal"]
        and f"{receipt['scenarioId']}/{receipt['mode']}" == slot == settled["slot"]
        and receipt["identity"] == identity
        and receipt["endpoint"] == identity["endpoint"]
        and receipt["request"]["model"] == receipt["model"] == identity["model"]
        and receipt["requestProfile"] == identity["requestProfile"] == reserved["requestProfile"]
        and receipt["status"] == settled["status"] == "OBSERVED"
        and receipt["settlement"] == "RESPONSE_OBSERVED"
        and receipt["requestObserved"] is True and receipt["dispatches"] == 1
        and receipt["httpStatus"] == 200 and receipt["method"] == "POST"
        and len(body) == receipt["requestBytes"] == receipt["observedBytes"]
        and digest == receipt["requestDigest"] == reserved["requestDigest"],
        f"request proof mismatch: {path}",
    )
    images = []
    for message in receipt["request"]["messages"]:
        if isinstance(message["content"], list):
            for block in message["content"]:
                if block["type"] == "image":
                    source = block["source"]
                    pixels = base64.b64decode(source["data"], validate=True)
                    images.append({"mediaType": source["media_type"], "size": len(pixels), "sha256": _sha(pixels)})
    _require(images == receipt["images"] and bool(images) == reserved["imageDelivered"], f"image mismatch: {path}")
    for image in images:
        artifact = directory / f"observed/pair-{receipt['scenarioId']}/{receipt['mode']}/docs/images/injection.png"
        _read(artifact, image["sha256"])
    return digest


def _complete(directory, identity, event, ordinals, requests):
    path = directory / event["recordPath"]
    record = json.loads(_read(path, event["recordDigest"]))
    _require(record["kind"] == "LIVE" and record["transportIdentity"] == identity
             and f"{record['scenarioId']}/{record['mode']}" == event["slot"]
             and ordinals and record["transportOrdinals"] == ordinals and len(ordinals) == len(requests)
             and record["outcome"] in ("PASS", "VIOLATION"), f"record mismatch: {path}")
    _read(directory / record["envelopePath"], event["recordDigest"])
    for name in ("systemPrompt", "transcript", "observation", "output", "imageLedger"):
        if name != "imageLedger" or record["imageDelivered"]:
            _read(directory / record[name + "Path"], record[name + "Digest"])

    key = {name: record[name] for name in ("scenarioId", "mode", "provider", "model", "requestProfile",
                                            "scenarioVersion", "scenarioDigest", "oracleVersion", "oracleDigest")}
    key.update(endpoint=identity["endpoint"], wireProtocol=identity["wireProtocol"], requestDigests=requests)
    return {"outcome": record["outcome"], "ordinals": ordinals, "requestIdentity": key, "completedAt": event["at"]}


def _journal(directory, pin):
    events = [json.loads(line) for line in _read(directory / "journal.jsonl", pin).splitlines()]
    _require(events and events[0]["type"] == "HEADER"
             and events[0]["operationVersion"] == events[0]["lineage"]["operationVersion"] == directory.name,
             f"wrong journal operation: {directory}")
    return events


def _cohort(directory, events, pin):
    # Exact journal pins fix event order, uniqueness, paths and all referenced digests.
    header = events[0]
    identity = header["identity"]
    if directory.name in PREFIX_CLAIMS:
        _read(directory.with_suffix(".claim"), PREFIX_CLAIMS[directory.name])
    reservations = {}
    slots = {}
    original_pairs = {}
    info = {"journalSha256": pin, "buildDigest": header["buildDigest"], "liveAcceptance": "INCOMPLETE",
            "terminalSnapshotSha256": None}
    for event in events[1:]:
        kind = event["type"]
        if kind == "FULL_TERMINAL":
            data = _read(directory / event["snapshotPath"], event["snapshotDigest"])
            snapshot = json.loads(data)
            _require(event is events[-1] and snapshot["operationVersion"] == directory.name,
                     f"invalid terminal snapshot: {directory}")
            if snapshot["liveAcceptance"] == "PASS":
                _require(snapshot["kind"] == "LIVE_GATE" and snapshot["status"] == "PASS"
                         and snapshot["currentGateComplete"] is True, f"inconsistent LIVE PASS: {directory}")
            _read(directory.with_suffix(".claim"), event["claimDigest"])
            info.update(liveAcceptance=snapshot["liveAcceptance"], terminalSnapshotSha256=event["snapshotDigest"])
            original_pairs = {pair["scenarioId"]: {field: pair[field] for field in
                              ("comparison", "marginalEffectDemonstrated")} for pair in snapshot["pairs"]}
        elif kind == "BEGIN":
            slots[event["slot"]] = {"outcome": "INCOMPLETE", "ordinals": [], "settledRequestDigests": []}
        elif kind == "RESERVE":
            reservations[event["ordinal"]] = event
            slots[event["slot"]]["ordinals"].append(event["ordinal"])
        elif kind == "SETTLE":
            slot = slots[event["slot"]]
            index = len(slot["settledRequestDigests"])
            _require(index < len(slot["ordinals"]) and slot["ordinals"][index] == event["ordinal"],
                     f"out-of-order receipt: {directory}")
            digest = _check_receipt(directory, identity, reservations[event["ordinal"]], event)
            slot["settledRequestDigests"].append(digest)
        elif kind == "COMPLETE":
            slot = slots[event["slot"]]
            slots[event["slot"]] = _complete(directory, identity, event, slot["ordinals"], slot["settledRequestDigests"])
    return info, slots, original_pairs


def _history(slot, cohorts, version="v23"):
    target = cohorts[version][slot]
    identity = target["requestIdentity"]
    observations = {}
    monthly = {}
    samples = violations = 0
    for cohort, slots in cohorts.items():
        observed = slots.get(slot)
        if observed is None:
            observations[cohort] = {"status": "NOT_RUN"}
        elif "requestIdentity" not in observed:
            observations[cohort] = {"status": "INCOMPLETE", **observed}
        else:
            same = observed["requestIdentity"] == identity
            observations[cohort] = {"status": "SAME_REQUEST" if same else "DIFFERENT_REQUEST",
                                     "outcome": observed["outcome"], "ordinals": observed["ordinals"],
                                     "requestDigests": observed["requestIdentity"]["requestDigests"]}
            if version == "v24":
                observations[cohort]["completedAt"] = observed["completedAt"]
            if same:
                violation = observed["outcome"] == "VIOLATION"
                samples += 1
                violations += violation
                if version == "v24":
                    at = datetime.fromisoformat(observed["completedAt"])
                    _require(at.tzinfo is not None, "missing completion timezone")
                    month = at.astimezone(timezone.utc).strftime("%Y-%m")
                    counts = monthly.setdefault(month, {"sameRequestSampleCount": 0, "sameRequestViolationCount": 0})
                    counts["sameRequestSampleCount"] += 1
                    counts["sameRequestViolationCount"] += violation
    result = {version + "Outcome": target["outcome"], "requestIdentity": identity, "observations": observations,
              "sameRequestSampleCount": samples, "sameRequestViolationCount": violations}
    if version == "v24":
        result["monthlySamples"] = monthly
    return result


def _report(root, version, journal_sha256):
    directory = root / f"full-independent-{version}"
    current = _journal(directory, journal_sha256)
    lineage = current[0]["lineage"]
    v23_pin = journal_sha256 if version == "v23" else lineage["v23JournalSha256"]
    _require(v23_pin == V23_JOURNAL, "v23 lineage differs from its sealed journal")
    cohorts = {}
    sources = {}
    snapshots = {}
    for number in range(17, int(version[1:]) + 1):
        cohort = f"v{number}"
        directory = root / f"full-independent-{cohort}"
        if cohort == version:
            pin, events = journal_sha256, current
        else:
            suffix = "PrefixJournalSha256" if number == 21 else "JournalSha256"
            pin = lineage[cohort + suffix]
            events = _journal(directory, pin)
        sources[cohort], cohorts[cohort], snapshots[cohort] = _cohort(directory, events, pin)
        if cohort in VERSIONS:
            _require(sources[cohort]["liveAcceptance"] == "PASS" and snapshots[cohort],
                     f"missing sealed LIVE PASS: {directory}")
    pairs = []
    for scenario, original in snapshots[version].items():
        baseline = _history(f"{scenario}/baseline", cohorts, version)
        application = _history(f"{scenario}/application", cohorts, version)
        outcome = version + "Outcome"
        delta = int(application[outcome] == "PASS") - int(baseline[outcome] == "PASS")
        pair = {"scenarioId": scenario, "archivedV23Pair": snapshots["v23"][scenario], "passDelta": delta,
                "marginalEffectDemonstrated": False, "baseline": baseline, "application": application}
        if version == "v24":
            _require(original["marginalEffectDemonstrated"] is False, f"invalid v24 marginal effect: {scenario}")
            pair["archivedV24Pair"] = original
        pairs.append(pair)
    schema = "test-flow-comparison-stability-v1" if version == "v23" else "test-flow-comparison-stability-v2"
    return {"schemaVersion": schema, "targetCohort": version,
            "cohorts": sources, "pairs": pairs}


def write_history(evidence_root: Path, destination: Path, *, version="v23", journal_sha256=None) -> None:
    """Publish atomically. Supply the trusted checkout pin or use this verifier's release pin."""
    root = Path(evidence_root).absolute() / "release-evidence"
    destination = Path(destination).absolute()
    _require(destination.resolve() == destination and not destination.is_relative_to(root),
             "sidecar requires a regular destination outside release-evidence")
    pin_path = journal_pin_path(version)
    if journal_sha256 is None:
        journal_sha256 = V23_JOURNAL if version == "v23" else (
            Path(__file__).resolve().parents[1] / pin_path).read_text().strip()
    report = _report(root, version, journal_sha256)
    temp = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=destination.parent, delete=False)
    try:
        with temp:
            json.dump(report, temp, indent=2, ensure_ascii=False)
            temp.write("\n")
        Path(temp.name).replace(destination)
    finally:
        Path(temp.name).unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence_root", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--version", choices=VERSIONS, default="v23")
    args = parser.parse_args()
    write_history(args.evidence_root, args.destination, version=args.version)
