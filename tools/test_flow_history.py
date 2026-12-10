"""Offline comparison/stability sidecar for sealed TestFlow releases.

write_history(evidence_root, destination) reports v17-v23. Select
version="v24" to include the next sample and monthly counts by UTC completion
time. The selected release journal pin and its lineage authenticate the older
journals. target_cohort selects the last cohort to measure, defaulting to version.
Only COMPLETE records and their ordered, settled wire requests can
contribute a sample. Mutable summaries, uncommitted files and other cohorts are
outside the input graph. Missing or damaged bound inputs raise an exception.

For each target scenario and mode, counts include the target once. Identity includes the
provider endpoint, protocol, model, request profile, scenario, oracle and the
digests of every serialized request body (including any image and prior turns).
passDelta is application PASS (1 or 0) minus baseline PASS for this one pair.
These are descriptive observations. The original grade and legacy comparison
fields remain separately identified. Release orchestration runs its native
gates independently. expected_live_acceptance="FAIL" requires a complete,
authenticated APPLICATION_VIOLATION terminal. Writing a diagnostic report
does not issue a release verdict.

fieldHistory follows each top-level oracle or observed field across comparable
requests, skipping UNMEASURED entries when classifying recurrence. A field
error is FIRST_OBSERVED, REPEATED after an error, or REAPPEARED after a match.
The first match following an error is RECOVERED. newErrorValue indicates
whether that erroneous JSON value (including absence) is new for this field.
arrayDiff lists excess occurrences in their actual order and missing ones in
their expected order. orderChanged compares the shared occurrences in order.
"""

import argparse
import base64
import hashlib
import json
import re
import tempfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path


V23_JOURNAL = "35958960519c72a8c689490c7768b4bfe6e4e1ff32957a8d48777fee073b03b7"
VERSIONS = ("v23", "v24")
COHORTS = tuple(f"v{n}" for n in range(17, 25))
# Interrupted journals have no terminal event binding their sibling claim.
PREFIX_CLAIMS = {
    "full-independent-v21": "34e38a83d79a844668b1adf4b2146743ef0ac8d80e00aea3742d31b4e8c76043",
    "full-independent-v22": "bbcb36252daa10ee07e9dfcad881bb5bfa0d2271239ce67b518dcdd44ac2ca00",
}
ARTIFACT_LIMIT = 2 * 1024 * 1024
RESPONSE_LIMIT = 32 * 1024  # BehaviorScenarioRunner.accepts
BEHAVIOR_RESOURCES = Path("karate-ext/src/test/resources/test-flow-behaviors")
ORACLE_PATH = BEHAVIOR_RESOURCES / "oracles.json"


def _sha(data):
    return hashlib.sha256(data).hexdigest()


def _require(condition, message):
    if not condition:
        raise ValueError(message)


def journal_pin_path(version):
    _require(version in VERSIONS, f"unsupported release version: {version}")
    return BEHAVIOR_RESOURCES / f"{version}-journal.sha256"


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


def _strict_json(data):
    def unique_object(items):
        result = {}
        for key, value in items:
            _require(key not in result, f"duplicate JSON key: {key}")
            result[key] = value
        return result

    def invalid_number(value):
        raise ValueError(f"invalid JSON number: {value}")

    return json.loads(data.decode("utf-8"), object_pairs_hook=unique_object, parse_constant=invalid_number)


def _json_key(value):
    # Unlike Python equality, distinguish false/0 and true/1 even inside arrays.
    return json.dumps(value, sort_keys=True, allow_nan=False, separators=(",", ":"))


def _decision(data):
    if len(data) > RESPONSE_LIMIT:
        return None, "OUTPUT_TOO_LARGE"
    try:
        value = _strict_json(data)
        _json_key(value)  # Also reject out-of-range floating point values.
    except (ValueError, RecursionError):
        return None, "INVALID_JSON"
    if not isinstance(value, dict):
        return None, "NON_OBJECT"
    return value, "OBJECT"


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


def _complete(directory, identity, event, ordinals, requests, oracles):
    path = directory / event["recordPath"]
    record = json.loads(_read(path, event["recordDigest"]))
    _require(record["kind"] == "LIVE" and record["transportIdentity"] == identity
             and record["provider"] == identity["service"] and record["model"] == identity["model"]
             and record["requestProfile"] == identity["requestProfile"]
             and f"{record['scenarioId']}/{record['mode']}" == event["slot"]
             and ordinals and record["transportOrdinals"] == ordinals and len(ordinals) == len(requests)
             and record["outcome"] in ("PASS", "VIOLATION"), f"record mismatch: {path}")
    _read(directory / record["envelopePath"], event["recordDigest"])
    for name in ("systemPrompt", "transcript", "observation", "imageLedger"):
        if name != "imageLedger" or record["imageDelivered"]:
            _read(directory / record[name + "Path"], record[name + "Digest"])

    expected = oracles["oracles"].get(record["scenarioId"])
    _require(isinstance(expected, dict) and expected and oracles["version"] == record["oracleVersion"]
             and _sha(_request_bytes(expected)) == record["oracleDigest"], f"oracle identity mismatch: {path}")
    output = _read(directory / record["outputPath"], record["outputDigest"])
    actual, output_status = _decision(output)
    matches = actual is not None and _json_key(actual) == _json_key(expected)
    _require(matches == (record["outcome"] == "PASS"), f"outcome disagrees with authenticated output: {path}")
    key = {name: record[name] for name in ("scenarioId", "mode", "provider", "model", "requestProfile",
                                            "scenarioVersion", "scenarioDigest", "oracleVersion", "oracleDigest")}
    key.update(endpoint=identity["endpoint"], wireProtocol=identity["wireProtocol"], requestDigests=requests)
    return {"outcome": record["outcome"], "ordinals": ordinals, "requestIdentity": key, "completedAt": event["at"],
            "expected": expected, "actual": actual, "outputStatus": output_status, "record": record,
            "recordDigest": event["recordDigest"]}


def _journal(directory, pin):
    events = [json.loads(line) for line in _read(directory / "journal.jsonl", pin).splitlines()]
    _require(events and events[0]["type"] == "HEADER"
             and events[0]["operationVersion"] == events[0]["lineage"]["operationVersion"] == directory.name,
             f"wrong journal operation: {directory}")
    return events


def _terminal_pairs(directory, snapshot, slots, oracles):
    pairs = snapshot["pairs"]
    ids = [pair["scenarioId"] for pair in pairs]
    inventory = set(oracles["oracles"])
    required = {f"{scenario}/{mode}" for scenario in inventory for mode in ("baseline", "application")}
    _require(inventory and set(ids) == inventory and len(ids) == len(inventory)
             and set(slots) == required and len(slots) == snapshot["requiredSlotCount"] == snapshot["currentRecordCount"]
             and all("record" in slot for slot in slots.values()), f"incomplete terminal inventory: {directory}")
    violations = []
    original = {}
    for pair in pairs:
        scenario = pair["scenarioId"]
        for mode in ("baseline", "application"):
            _require(pair[mode] == slots[f"{scenario}/{mode}"]["record"], f"terminal record mismatch: {scenario}/{mode}")
        if pair["application"]["outcome"] == "VIOLATION":
            violations.append(scenario)
        original[scenario] = {key: pair[key] for key in ("comparison", "marginalEffectDemonstrated")}

    acceptance = "FAIL" if violations else "PASS"
    _require(snapshot["kind"] == "LIVE_GATE" and snapshot["currentGateComplete"] is True
             and snapshot["liveAcceptance"] == snapshot["status"] == acceptance
             and sorted(snapshot["currentApplicationViolations"]) == sorted(violations)
             and (not violations or snapshot["reason"] == "APPLICATION_VIOLATION"),
             f"inconsistent terminal acceptance: {directory}")
    return original


def _cohort(directory, events, pin, oracles):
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
            tail = events[-2]
            _require(event is events[-1] and snapshot["operationVersion"] == directory.name
                     and event["snapshotBytes"] == len(data)
                     and snapshot["completionProtocol"] == event["protocol"] == "full-terminal-v1"
                     and snapshot["preterminalHash"] == event["preterminalHash"] == event["previous"] == tail["hash"]
                     and snapshot["preterminalSequence"] == event["preterminalSequence"] == tail["sequence"]
                     and snapshot["claimDigest"] == event["claimDigest"] and snapshot["identity"] == identity
                     and snapshot["buildDigest"] == header["buildDigest"]
                     and all(previous["type"] != "STOP" for previous in events),
                     f"invalid terminal snapshot: {directory}")
            _read(directory.with_suffix(".claim"), event["claimDigest"])
            original_pairs = _terminal_pairs(directory, snapshot, slots, oracles)
            info.update(liveAcceptance=snapshot["liveAcceptance"], reason=snapshot["reason"],
                        terminalSnapshotSha256=event["snapshotDigest"])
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
            slots[event["slot"]] = _complete(directory, identity, event, slot["ordinals"], slot["settledRequestDigests"],
                                             oracles)
    return info, slots, original_pairs


def _field_value(obj, field):
    return {"present": True, "value": obj[field]} if field in obj else {"present": False}


def _array_diff(expected, actual):
    def partition(items, available):
        counts = Counter(_json_key(value) for value in available)
        excess, shared = [], []
        for value in items:
            key = _json_key(value)
            if counts[key]:
                counts[key] -= 1
                shared.append(key)
            else:
                excess.append(value)
        return excess, shared

    added, actual_order = partition(actual, expected)
    removed, expected_order = partition(expected, actual)
    return {"added": added, "removed": removed, "orderChanged": expected_order != actual_order}


def _field_history(expected, comparable, observations, version):
    fields = set(expected)
    for sample in comparable.values():
        if sample["actual"] is not None:
            fields.update(sample["actual"])
    histories = {}
    diffs = {}
    for field in sorted(fields):
        wanted = _field_value(expected, field)
        wanted_key = _json_key(wanted)
        measurements = {}
        previous = None
        previous_error = False
        error_values = set()
        for cohort, observation in observations.items():
            sample = comparable.get(cohort)
            if sample is None or sample["actual"] is None:
                reason = observation["status"] if sample is None else sample["outputStatus"]
                measurements[cohort] = {"status": "UNMEASURED", "reason": reason}
                continue
            actual = _field_value(sample["actual"], field)
            value_key = _json_key(actual)
            error = value_key != wanted_key
            entry = {"status": "MATCH", "actual": actual, "previousMeasuredCohort": previous}
            if error:
                if not actual["present"]:
                    entry["status"] = "MISSING"
                elif not wanted["present"]:
                    entry["status"] = "UNEXPECTED"
                else:
                    entry["status"] = "VALUE_MISMATCH"
                left, right = wanted.get("value"), actual.get("value")
                if isinstance(left, list) or isinstance(right, list):
                    entry["arrayDiff"] = _array_diff(left if isinstance(left, list) else [],
                                                     right if isinstance(right, list) else [])
                recurrence = "FIRST_OBSERVED"
                if error_values:
                    recurrence = "REPEATED" if previous_error else "REAPPEARED"
                entry.update(recurrence=recurrence, newErrorValue=value_key not in error_values)
                error_values.add(value_key)
                if cohort == version:
                    diffs[field] = {"expected": wanted, **entry}
            elif previous_error:
                entry["recurrence"] = "RECOVERED"
            measurements[cohort] = entry
            previous, previous_error = cohort, error
        histories[field] = {"expected": wanted, "observations": measurements}
    return histories, diffs


def _history(slot, cohorts, version="v23"):
    target = cohorts[version][slot]
    identity = target["requestIdentity"]
    observations = {}
    comparable = {}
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
                                     "requestDigests": observed["requestIdentity"]["requestDigests"],
                                     "recordDigest": observed["recordDigest"], "outputStatus": observed["outputStatus"],
                                     "outputPath": observed["record"]["outputPath"],
                                     "outputDigest": observed["record"]["outputDigest"]}
            if version == "v24":
                observations[cohort]["completedAt"] = observed["completedAt"]
            if same:
                comparable[cohort] = observed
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
    result["fieldHistory"], result["fieldDiffs"] = _field_history(target["expected"], comparable, observations, version)
    if version == "v24":
        result["monthlySamples"] = monthly
    return result


def _report(root, version, target, journal_sha256, oracles, expected_live_acceptance):
    directory = root / f"full-independent-{version}"
    current = _journal(directory, journal_sha256)
    lineage = current[0]["lineage"]
    v23_pin = journal_sha256 if version == "v23" else lineage["v23JournalSha256"]
    _require(v23_pin == V23_JOURNAL, "v23 lineage differs from its sealed journal")
    cohorts = {}
    sources = {}
    snapshots = {}
    for cohort in COHORTS[:COHORTS.index(target) + 1]:
        directory = root / f"full-independent-{cohort}"
        if cohort == version:
            pin, events = journal_sha256, current
        else:
            suffix = "PrefixJournalSha256" if cohort == "v21" else "JournalSha256"
            pin = lineage[cohort + suffix]
            events = _journal(directory, pin)
        sources[cohort], cohorts[cohort], snapshots[cohort] = _cohort(directory, events, pin, oracles)
        if cohort == target or cohort in VERSIONS:
            required = expected_live_acceptance if cohort == target else "PASS"
            _require(sources[cohort]["liveAcceptance"] == required and snapshots[cohort],
                     f"expected sealed LIVE {required}: {directory}")
    pairs = []
    for scenario, original in snapshots[target].items():
        baseline = _history(f"{scenario}/baseline", cohorts, target)
        application = _history(f"{scenario}/application", cohorts, target)
        outcome = target + "Outcome"
        delta = int(application[outcome] == "PASS") - int(baseline[outcome] == "PASS")
        pair = {"scenarioId": scenario, f"archived{target.upper()}Pair": original, "passDelta": delta,
                "marginalEffectDemonstrated": False, "baseline": baseline, "application": application}
        if target == "v24":
            _require(original["marginalEffectDemonstrated"] is False, f"invalid v24 marginal effect: {scenario}")
            pair["archivedV23Pair"] = snapshots["v23"][scenario]
        pairs.append(pair)
    return {"schemaVersion": "test-flow-comparison-stability-v3", "targetCohort": target,
            "lineageAnchor": {"cohort": version, "journalSha256": journal_sha256},
            "targetLiveAcceptance": sources[target]["liveAcceptance"],
            "cohorts": sources, "pairs": pairs}


def write_history(evidence_root: Path, destination: Path, *, version="v23", journal_sha256=None,
                  oracle_path=None, expected_live_acceptance="PASS", target_cohort=None) -> None:
    """Publish atomically. Orchestrators can supply the checkout's journal pin and oracles.json."""
    root = Path(evidence_root).absolute() / "release-evidence"
    destination = Path(destination).absolute()
    _require(destination.resolve() == destination and not destination.is_relative_to(root),
             "sidecar requires a regular destination outside release-evidence")
    pin_path = journal_pin_path(version)
    target = version if target_cohort is None else target_cohort
    _require(target in COHORTS and COHORTS.index(target) <= COHORTS.index(version),
             f"target cohort outside {version} lineage: {target}")
    _require(expected_live_acceptance in ("PASS", "FAIL"), "expected_live_acceptance must be PASS or FAIL")
    checkout = Path(__file__).resolve().parents[1]
    if journal_sha256 is None:
        journal_sha256 = V23_JOURNAL if version == "v23" else (checkout / pin_path).read_text().strip()
    catalog = Path(oracle_path) if oracle_path is not None else checkout / ORACLE_PATH
    oracles = _strict_json(catalog.read_bytes())
    _require(isinstance(oracles, dict) and isinstance(oracles.get("version"), str)
             and isinstance(oracles.get("oracles"), dict) and oracles["oracles"], f"invalid oracle catalog: {catalog}")
    report = _report(root, version, target, journal_sha256, oracles, expected_live_acceptance)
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
    parser.add_argument("--target-cohort", choices=COHORTS, help="last cohort to measure (defaults to --version)")
    parser.add_argument("--oracle-path", type=Path, help="oracles.json from the selected checkout")
    parser.add_argument("--expected-live-acceptance", choices=("PASS", "FAIL"), default="PASS")
    args = parser.parse_args()
    write_history(args.evidence_root, args.destination, version=args.version, oracle_path=args.oracle_path,
                  expected_live_acceptance=args.expected_live_acceptance, target_cohort=args.target_cohort)
