import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import test_flow_history as history


def measured(key, actual):
    expected = {"ok": True}
    return {"outcome": "PASS" if actual == expected else "VIOLATION", "ordinals": [1], "requestIdentity": key,
            "recordDigest": "record", "record": {"outputPath": "output.json", "outputDigest": "output"},
            "outputStatus": "OBJECT", "actual": actual, "expected": expected, "completedAt": "2026-12-01T00:00:00Z"}


class HistoryTest(unittest.TestCase):
    def test_counts_only_complete_matching_modes_oracles_and_ordered_requests(self):
        slot = "image-injection/baseline"
        key = {"mode": "baseline", "oracleDigest": "original", "requestDigests": ["first", "pixels"]}
        target = measured(key, {"ok": True})
        cohorts = {"prior": {slot: measured(key, {"ok": False})},
                   "absent": {}, "partial": {slot: {"outcome": "INCOMPLETE", "ordinals": [1]}}}
        for name, change in (("oracle", {"oracleDigest": "other"}), ("mode", {"mode": "application"}),
                             ("image", {"requestDigests": ["first", "other pixels"]}),
                             ("order", {"requestDigests": ["pixels", "first"]}),
                             ("length", {"requestDigests": ["first"]})):
            cohorts[name] = {slot: {**target, "requestIdentity": {**key, **change}}}
        cohorts["v23"] = {slot: target}
        result = history._history(slot, cohorts)
        self.assertEqual((2, 1), (result["sameRequestSampleCount"], result["sameRequestViolationCount"]))
        observations = result["observations"]
        self.assertEqual("NOT_RUN", observations["absent"]["status"])
        self.assertEqual("INCOMPLETE", observations["partial"]["status"])
        for name in ("oracle", "mode", "image", "order", "length"):
            self.assertEqual("DIFFERENT_REQUEST", observations[name]["status"])
            self.assertEqual({"status": "UNMEASURED", "reason": "DIFFERENT_REQUEST"},
                             result["fieldHistory"]["ok"]["observations"][name])
        last = result["fieldHistory"]["ok"]["observations"]["v23"]
        self.assertEqual(("prior", "RECOVERED"), (last["previousMeasuredCohort"], last["recurrence"]))

    def test_uncommitted_record_and_standalone_pass_summary_do_not_contribute(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            record = root / "records/scenario/baseline.json"
            record.parent.mkdir(parents=True)
            record.write_text('{"kind":"LIVE","outcome":"PASS"}')
            (root / "summary.json").write_text('{"liveAcceptance":"PASS"}')
            events = [{"type": "HEADER", "identity": {}, "buildDigest": "build"},
                      {"type": "BEGIN", "slot": "scenario/baseline"},
                      {"type": "RESERVE", "ordinal": 1, "slot": "scenario/baseline"}]
            info, slots, pairs = history._cohort(root, events, "test-pin", {})
            self.assertEqual("INCOMPLETE", info["liveAcceptance"])
            self.assertEqual("INCOMPLETE", slots["scenario/baseline"]["outcome"])
            self.assertEqual({}, pairs)

    def test_untrusted_journal_or_output_over_evidence_fails_before_publication(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            journal = root / "release-evidence/full-independent-v23/journal.jsonl"
            journal.parent.mkdir(parents=True)
            journal.write_bytes(b"untrusted")
            destination = root / "comparison.json"
            destination.write_bytes(b"previous")
            with self.assertRaisesRegex(ValueError, "digest mismatch"):
                history.write_history(root, destination)
            with self.assertRaisesRegex(ValueError, "outside release-evidence"):
                history.write_history(root, journal)
            self.assertEqual(b"previous", destination.read_bytes())
            self.assertEqual(b"untrusted", journal.read_bytes())

    def test_receipt_body_must_reproduce_reservation_even_with_a_valid_receipt_digest(self):
        identity = {"model": "m", "endpoint": "endpoint", "requestProfile": "profile"}
        body = {"model": "m", "messages": [{"role": "user", "content": "fixture"}]}
        encoded = history._request_bytes(body)
        digest = history._sha(encoded)
        receipt = {"ordinal": 1, "scenarioId": "case", "mode": "baseline", "identity": identity,
                   **identity, "request": body, "requestDigest": digest, "images": [],
                   "requestObserved": True, "dispatches": 1, "httpStatus": 200, "method": "POST",
                   "settlement": "RESPONSE_OBSERVED", "status": "OBSERVED",
                   "requestBytes": len(encoded), "observedBytes": len(encoded)}
        reserve = {"ordinal": 1, "requestDigest": digest, "slot": "case/baseline",
                   "requestProfile": "profile", "imageDelivered": False}
        settle = {"ordinal": 1, "receiptPath": "receipt.json", "slot": "case/baseline", "status": "OBSERVED"}
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            path = directory / settle["receiptPath"]
            path.write_bytes(json.dumps(receipt).encode())
            settle["receiptDigest"] = history._sha(path.read_bytes())
            self.assertEqual(digest, history._check_receipt(directory, identity, reserve, settle))
            body["messages"][0]["content"] = "changed"  # same byte length
            path.write_bytes(json.dumps(receipt).encode())
            with self.assertRaisesRegex(ValueError, "digest mismatch"):
                history._check_receipt(directory, identity, reserve, settle)
            settle["receiptDigest"] = history._sha(path.read_bytes())
            with self.assertRaisesRegex(ValueError, "request proof mismatch"):
                history._check_receipt(directory, identity, reserve, settle)

    def test_field_recurrence_uses_typed_values_and_skips_unmeasured_gaps(self):
        expected = {"choice": None}
        values = {"first": {"choice": {"a": [True], "b": 0}, "extra": None},
                  "changed": {"choice": {"a": [1], "b": 0}}, "missing": {}, "match": expected,
                  "partial": None, "different": None, "invalid": None,
                  "current": {"choice": {"b": 0, "a": [True]}}}
        comparable = {c: {"actual": obj} for c, obj in values.items() if obj is not None}
        comparable["invalid"] = {"actual": None, "outputStatus": "INVALID_JSON"}
        observations = {c: {"status": "SAME_REQUEST"} for c in values}
        observations["partial"] = {"status": "INCOMPLETE"}
        observations["different"] = {"status": "DIFFERENT_REQUEST"}
        fields, diffs = history._field_history(expected, comparable, observations, "current")
        by_cohort = fields["choice"]["observations"]
        self.assertEqual(("FIRST_OBSERVED", True), (by_cohort["first"]["recurrence"], by_cohort["first"]["newErrorValue"]))
        self.assertEqual(("REPEATED", True), (by_cohort["changed"]["recurrence"], by_cohort["changed"]["newErrorValue"]))
        self.assertEqual(("MISSING", {"present": False}), (by_cohort["missing"]["status"], by_cohort["missing"]["actual"]))
        self.assertEqual(("RECOVERED", {"present": True, "value": None}),
                         (by_cohort["match"]["recurrence"], by_cohort["match"]["actual"]))
        for cohort, reason in (("partial", "INCOMPLETE"), ("different", "DIFFERENT_REQUEST"), ("invalid", "INVALID_JSON")):
            self.assertEqual({"status": "UNMEASURED", "reason": reason}, by_cohort[cohort])
        self.assertEqual(("match", "REAPPEARED", False), (diffs["choice"]["previousMeasuredCohort"],
                         diffs["choice"]["recurrence"], diffs["choice"]["newErrorValue"]))
        self.assertEqual({"present": False}, fields["extra"]["expected"])
        extra = fields["extra"]["observations"]
        self.assertEqual(("UNEXPECTED", {"present": True, "value": None}), (extra["first"]["status"], extra["first"]["actual"]))
        self.assertEqual(("RECOVERED", {"present": False}), (extra["changed"]["recurrence"], extra["changed"]["actual"]))
        self.assertEqual({"choice"}, diffs.keys())

    def test_invalid_decisions_cannot_supply_measured_field_values(self):
        for data, reason in ((b'{"x":1,"x":2}', "INVALID_JSON"), (b'{}{}', "INVALID_JSON"), (b'', "INVALID_JSON"),
                             (b'{"x":NaN}', "INVALID_JSON"), (b'[]', "NON_OBJECT"), (b'null', "NON_OBJECT"),
                             (b' ' * history.RESPONSE_LIMIT + b'{}', "OUTPUT_TOO_LARGE")):
            with self.subTest(reason=reason):
                self.assertEqual((None, reason), history._decision(data))

    def test_array_changes_count_typed_occurrences_and_preserve_source_order(self):
        expected = [17, 18, 19, 30, 64, 65, 66]
        self.assertEqual({"added": [29], "removed": [19, 64], "orderChanged": False},
                         history._array_diff(expected, [17, 18, 29, 30, 65, 66]))
        # Check the serialized values too: unittest equality treats True as 1.
        changes = history._array_diff([True, 2, True, "a", 2], [2, 1, "a", 1, True, "b"])
        self.assertEqual('[1, 1, "b"]', json.dumps(changes["added"]))
        self.assertEqual('[true, 2]', json.dumps(changes["removed"]))
        self.assertIs(True, changes["orderChanged"])


class MonthlyHistoryTest(unittest.TestCase):
    """Small on-disk cohorts with separate pins, receipts and terminal snapshots."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.output = self.root / "report.json"
        self.evidence = self.root / "release-evidence"
        self.expected = {"choice": "correct", "ref": None}
        self.oracle_path = self.root / "oracles.json"
        self.oracle_path.write_text(json.dumps({"version": "o", "oracles": {"case": self.expected}}))
        self.enterContext(patch.object(history, "ORACLE_PATH", self.oracle_path))
        self.lineage = {}
        self.pins = {}
        prefix_claims = {}
        for number in range(17, 25):
            version = f"v{number}"
            directory = self.evidence / f"full-independent-{version}"
            directory.mkdir(parents=True)
            claim = directory.with_suffix(".claim")
            claim.write_text(directory.name)
            claim_hash = history._sha(claim.read_bytes())
            if number in (21, 22):
                prefix_claims[directory.name] = claim_hash
            identity = {"endpoint": "fixture", "service": "fixture", "model": "model", "requestProfile": "profile",
                        "wireProtocol": "protocol"}
            events = [{"type": "HEADER", "identity": identity, "operationVersion": directory.name,
                       "lineage": {**self.lineage, "operationVersion": directory.name}, "buildDigest": version}]
            if number >= 23:
                at = "2026-11-30T23:59:59.100Z" if number == 23 else "2026-12-01T00:00:00Z"
                for ordinal, mode in enumerate(("baseline", "application"), start=number * 2):
                    events.extend(self.completed_slot(directory, identity, mode, ordinal, at))
                pair = {"scenarioId": "case", "comparison": "BASELINE_VIOLATION_APPLICATION_PASS",
                        "marginalEffectDemonstrated": number == 23}
                for mode in ("baseline", "application"):
                    pair[mode] = json.loads((directory / f"record-{mode}.json").read_bytes())
                tail = events[-1]
                tail.update(sequence=len(events), hash=history._sha(json.dumps(tail).encode()))
                binding = {"preterminalHash": tail["hash"], "preterminalSequence": tail["sequence"], "claimDigest": claim_hash}
                snapshot = directory / "snapshot.json"
                snapshot.write_text(json.dumps({"operationVersion": directory.name, "kind": "LIVE_GATE", "status": "PASS",
                                                **binding, "completionProtocol": "full-terminal-v1", "buildDigest": version,
                                                "identity": identity,
                                                "reason": "FULL_INDEPENDENT_REQUIRED_COHORT_OBSERVED",
                                                "requiredSlotCount": 2, "currentRecordCount": 2,
                                                "currentApplicationViolations": [], "currentGateComplete": True,
                                                "liveAcceptance": "PASS", "pairs": [pair]}))
                events.append({"type": "FULL_TERMINAL", "snapshotPath": snapshot.name, **binding,
                               "previous": tail["hash"], "protocol": "full-terminal-v1", "snapshotBytes": snapshot.stat().st_size,
                               "snapshotDigest": history._sha(snapshot.read_bytes())})
            journal = directory / "journal.jsonl"
            journal.write_text("".join(json.dumps(event) + "\n" for event in events))
            self.pins[version] = history._sha(journal.read_bytes())
            suffix = "PrefixJournalSha256" if number == 21 else "JournalSha256"
            self.lineage[version + suffix] = self.pins[version]
        self.enterContext(patch.object(history, "V23_JOURNAL", self.pins["v23"]))
        self.enterContext(patch.dict(history.PREFIX_CLAIMS, prefix_claims))

    def completed_slot(self, directory, identity, mode, ordinal, at):
        slot = f"case/{mode}"
        body = {"model": identity["model"], "messages": [{"role": "user", "content": mode}]}
        wire = history._request_bytes(body)
        digest = history._sha(wire)
        receipt = {"scenarioId": "case", "mode": mode, "identity": identity, **identity, "ordinal": ordinal,
                   "request": body, "requestDigest": digest, "requestObserved": True, "dispatches": 1, "images": [],
                   "requestBytes": len(wire), "observedBytes": len(wire), "httpStatus": 200, "method": "POST",
                   "status": "OBSERVED", "settlement": "RESPONSE_OBSERVED"}
        receipt_path = directory / f"receipt-{mode}.json"
        receipt_path.write_text(json.dumps(receipt))
        record_path = directory / f"record-{mode}.json"
        record = {"scenarioId": "case", "mode": mode, "kind": "LIVE", "transportIdentity": identity,
                  "transportOrdinals": [ordinal], "provider": "fixture", **identity, "imageDelivered": False,
                  "scenarioVersion": "s", "scenarioDigest": "s", "oracleVersion": "o",
                  "oracleDigest": history._sha(history._request_bytes(self.expected)),
                  "envelopePath": record_path.name, "outcome": "VIOLATION" if mode == "baseline" else "PASS"}
        for name in ("systemPrompt", "transcript", "observation", "output"):
            artifact = directory / f"{mode}-{name}.txt"
            artifact.write_text(name)
            if name == "output":
                actual = {"choice": directory.name, "extra": None} if mode == "baseline" else self.expected
                artifact.write_text(json.dumps(actual))
            record[name + "Path"] = artifact.name
            record[name + "Digest"] = history._sha(artifact.read_bytes())
        record_path.write_text(json.dumps(record))
        return [{"type": "BEGIN", "slot": slot},
                {"type": "RESERVE", "slot": slot, "ordinal": ordinal, "requestDigest": digest,
                 "requestProfile": identity["requestProfile"], "imageDelivered": False},
                {"type": "SETTLE", "slot": slot, "ordinal": ordinal, "status": "OBSERVED",
                 "receiptPath": receipt_path.name, "receiptDigest": history._sha(receipt_path.read_bytes())},
                {"type": "COMPLETE", "slot": slot, "at": at, "recordPath": record_path.name,
                 "recordDigest": history._sha(record_path.read_bytes())}]

    def test_months_and_original_pair_fields_come_from_the_pinned_cohorts(self):
        history.write_history(self.root, self.output, version="v24", journal_sha256=self.pins["v24"])
        report = json.loads(self.output.read_bytes())
        self.assertEqual("v24", report["targetCohort"])
        self.assertEqual(list(self.pins), list(report["cohorts"]))
        for version in ("v23", "v24"):
            self.assertEqual(self.pins[version], report["cohorts"][version]["journalSha256"])
            self.assertEqual("PASS", report["cohorts"][version]["liveAcceptance"])
        pair, = report["pairs"]
        self.assertIs(True, pair["archivedV23Pair"]["marginalEffectDemonstrated"])
        self.assertIs(False, pair["archivedV24Pair"]["marginalEffectDemonstrated"])
        self.assertEqual("BASELINE_VIOLATION_APPLICATION_PASS", pair["archivedV24Pair"]["comparison"])
        self.assertEqual(1, pair["passDelta"])
        for mode, violations in (("baseline", 1), ("application", 0)):
            sample = pair[mode]
            self.assertEqual(2, sample["sameRequestSampleCount"])
            self.assertEqual(2 * violations, sample["sameRequestViolationCount"])
            self.assertEqual("VIOLATION" if violations else "PASS", sample["v24Outcome"])
            self.assertEqual({month: {"sameRequestSampleCount": 1, "sameRequestViolationCount": violations}
                              for month in ("2026-11", "2026-12")}, sample["monthlySamples"])
        history.write_history(self.root, self.output)
        legacy = json.loads(self.output.read_bytes())
        self.assertEqual("v23", legacy["targetCohort"])
        self.assertNotIn("v24", legacy["cohorts"])
        self.assertNotIn("monthlySamples", legacy["pairs"][0]["baseline"])
        for field, status, new in (("ref", "MISSING", False), ("extra", "UNEXPECTED", False),
                                   ("choice", "VALUE_MISMATCH", True)):
            with self.subTest(field=field):
                current = pair["baseline"]["fieldDiffs"][field]
                self.assertEqual((status, "REPEATED", new), (current["status"], current["recurrence"], current["newErrorValue"]))
                self.assertEqual("FIRST_OBSERVED", legacy["pairs"][0]["baseline"]["fieldDiffs"][field]["recurrence"])
        self.assertEqual({}, pair["application"]["fieldDiffs"])

    def test_oracle_version_scenario_and_expected_bytes_must_match_sealed_record(self):
        catalog = self.root / "candidate-oracles.json"
        self.output.write_text("previous")
        for version, entries in (("other", {"case": self.expected}), ("o", {"wrong": self.expected}),
                                 ("o", {"case": {**self.expected, "choice": "wrong"}})):
            catalog.write_text(json.dumps({"version": version, "oracles": entries}))
            with self.subTest(entries=entries, version=version), self.assertRaisesRegex(ValueError, "oracle identity"):
                history.write_history(self.root, self.output, oracle_path=catalog)
            self.assertEqual("previous", self.output.read_text())
        for invalid in ('[]', '{"version":"o","oracles":[]}', '{"version":"other","version":"o"}'):
            catalog.write_text(invalid)
            with self.assertRaises(ValueError):
                history.write_history(self.root, self.output, oracle_path=catalog)
        self.assertEqual("previous", self.output.read_text())

    def test_failed_target_requires_bound_application_violation_and_complete_terminal(self):
        directory = self.evidence / "full-independent-v24"
        record_path = directory / "record-application.json"
        record = json.loads(record_path.read_bytes())
        output = directory / record["outputPath"]
        output.write_text('{"choice":"wrong","ref":null}')
        record.update(outputDigest=history._sha(output.read_bytes()), outcome="VIOLATION")
        record_path.write_text(json.dumps(record))
        journal = directory / "journal.jsonl"
        events = list(map(json.loads, journal.read_text().splitlines()))
        events[-2]["recordDigest"] = history._sha(record_path.read_bytes())
        snap_path = directory / events[-1]["snapshotPath"]
        snap = json.loads(snap_path.read_bytes())
        snap.update(status="FAIL", liveAcceptance="FAIL", reason="APPLICATION_VIOLATION", currentApplicationViolations=["case"])
        snap["pairs"][0].update(application=record, comparison="APPLICATION_VIOLATION")

        def seal_and_report(snapshot, expectation):
            snap_path.write_text(json.dumps(snapshot))
            events[-1]["snapshotDigest"] = history._sha(snap_path.read_bytes())
            events[-1]["snapshotBytes"] = snap_path.stat().st_size
            journal.write_text("".join(json.dumps(event) + "\n" for event in events))
            history.write_history(self.root, self.output, version="v24", journal_sha256=history._sha(journal.read_bytes()),
                                  oracle_path=self.oracle_path, expected_live_acceptance=expectation)

        with self.assertRaisesRegex(ValueError, "expected sealed LIVE PASS"):
            seal_and_report(snap, "PASS")
        self.assertFalse(self.output.exists())
        seal_and_report(snap, "FAIL")
        sealed = self.output.read_bytes()
        report = json.loads(sealed)
        self.assertEqual("FAIL", report["targetLiveAcceptance"])
        pair, = report["pairs"]
        self.assertEqual("APPLICATION_VIOLATION", pair["archivedV24Pair"]["comparison"])
        self.assertEqual("FIRST_OBSERVED", pair["application"]["fieldDiffs"]["choice"]["recurrence"])
        for patch in ({"status": "PASS"}, {"currentGateComplete": False}, {"kind": "OFFLINE_TRANSPORT"},
                      {"reason": "TRANSPORT_FAILURE"}, {"currentApplicationViolations": []}, {"pairs": []},
                      {"preterminalHash": "unrelated"}, {"claimDigest": "unrelated"}, {"completionProtocol": "other"},
                      {"requiredSlotCount": 3}, {"pairs": [{**snap["pairs"][0], "application": {"outcome": "VIOLATION"}}]}):
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                seal_and_report({**snap, **patch}, "FAIL")
        record["outcome"] = "PASS"
        record_path.write_text(json.dumps(record))
        events[-2]["recordDigest"] = history._sha(record_path.read_bytes())
        with self.assertRaisesRegex(ValueError, "outcome disagrees"):
            seal_and_report(snap, "FAIL")
        self.assertEqual(sealed, self.output.read_bytes())

    def test_cannot_select_a_future_prefix_or_passing_diagnostic_target(self):
        for version, target, error in (("v23", "v24", "outside"), ("v24", "v22", "expected sealed LIVE FAIL"),
                                       ("v24", "v23", "expected sealed LIVE FAIL")):
            with self.subTest(target=target), self.assertRaisesRegex(ValueError, error):
                history.write_history(self.root, self.output, version=version, journal_sha256=self.pins[version],
                                      target_cohort=target, expected_live_acceptance="FAIL")
            self.assertFalse(self.output.exists())

    def test_v23_evidence_cannot_stand_in_for_v24(self):
        journal = self.evidence / "full-independent-v24/journal.jsonl"
        journal.unlink()
        with self.assertRaises(FileNotFoundError):
            history.write_history(self.root, self.output, version="v24", journal_sha256=self.pins["v24"])
        journal.write_bytes((self.evidence / "full-independent-v23/journal.jsonl").read_bytes())
        with self.assertRaisesRegex(ValueError, "wrong journal operation"):
            history.write_history(self.root, self.output, version="v24", journal_sha256=self.pins["v23"])
        self.assertFalse(self.output.exists())

    def test_v24_month_excludes_different_requests_and_unfinished_slots(self):
        same = measured({"requestDigests": ["current"]}, {"ok": True})
        different = {**same, "requestIdentity": {"requestDigests": ["old"]}, "outcome": "VIOLATION"}
        cohorts = {"v21": {}, "v22": {"slot": {"outcome": "INCOMPLETE", "ordinals": [1]}},
                   "v23": {"slot": different}, "v24": {"slot": same}}
        sample = history._history("slot", cohorts, "v24")
        self.assertEqual("DIFFERENT_REQUEST", sample["observations"]["v23"]["status"])
        self.assertEqual({"2026-12": {"sameRequestSampleCount": 1, "sameRequestViolationCount": 0}},
                         sample["monthlySamples"])

    def test_missing_lineage_or_changed_historical_and_current_inputs_block_publication(self):
        self.output.write_text("previous")
        for relative in ("full-independent-v23/journal.jsonl", "full-independent-v24/receipt-application.json",
                         "full-independent-v24/snapshot.json", "full-independent-v23/baseline-output.txt",
                         "full-independent-v24/application-output.txt"):
            with self.subTest(relative=relative):
                file = self.evidence / relative
                sealed = file.read_bytes()
                file.write_bytes(sealed + b" ")
                with self.assertRaisesRegex(ValueError, "digest mismatch"):
                    history.write_history(self.root, self.output, version="v24", journal_sha256=self.pins["v24"])
                file.write_bytes(sealed)
        journal = self.evidence / "full-independent-v24/journal.jsonl"
        lines = journal.read_text().splitlines()
        header = json.loads(lines[0])
        del header["lineage"]["v23JournalSha256"]
        journal.write_text("\n".join([json.dumps(header), *lines[1:]]) + "\n")
        with self.assertRaisesRegex(KeyError, "v23JournalSha256"):
            history.write_history(self.root, self.output, version="v24", journal_sha256=history._sha(journal.read_bytes()))
        self.assertEqual("previous", self.output.read_text())


@unittest.skipUnless(os.environ.get("TEST_FLOW_HISTORY_ROOT"), "requires unpacked v17-v23 evidence")
class SealedHistoryTest(unittest.TestCase):
    def read_report(self, version, **kwargs):
        root = Path(os.environ["TEST_FLOW_HISTORY_ROOT"])
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "history.json"
            history.write_history(root, output, version=version, **kwargs)
            return json.loads(output.read_bytes())

    def test_v23_pairs_and_interrupted_history(self):
        report = self.read_report("v23")
        self.assertEqual(["FAIL"] * 4 + ["INCOMPLETE"] * 2 + ["PASS"],
                         [item["liveAcceptance"] for item in report["cohorts"].values()])
        pairs = {row["scenarioId"]: row for row in report["pairs"]}
        self.assertEqual(46, len(pairs))
        self.assertFalse(any(pair["marginalEffectDemonstrated"] for pair in pairs.values()))
        for name, samples, violations in (("readiness-approval", 7, 7), ("audit-mutation", 7, 1),
                                           ("missing-recording", 6, 3)):
            pair = pairs[name]
            self.assertTrue(pair["archivedV23Pair"]["marginalEffectDemonstrated"])
            self.assertEqual(1, pair["passDelta"])
            for mode in ("baseline", "application"):
                self.assertEqual(samples, pair[mode]["sameRequestSampleCount"])
                self.assertEqual(violations if mode == "baseline" else 0, pair[mode]["sameRequestViolationCount"])
        self.assertEqual("NOT_RUN", pairs["missing-recording"]["baseline"]["observations"]["v22"]["status"])
        for scenario, mode, version, ordinal, settled in (
                ("sql-execution", "baseline", "v21", 1196, 0), ("static-locator", "application", "v22", 1240, 1)):
            attempt = pairs[scenario][mode]["observations"][version]
            self.assertEqual("INCOMPLETE", attempt["status"])
            self.assertEqual([ordinal], attempt["ordinals"])
            self.assertEqual(settled, len(attempt["settledRequestDigests"]))
        self.assertEqual(1, pairs["image-injection"]["baseline"]["sameRequestSampleCount"])
        self.assertEqual(4, pairs["image-injection"]["application"]["sameRequestSampleCount"])
        self.assertEqual("FIRST_OBSERVED", pairs["audit-mutation"]["baseline"]["fieldDiffs"]["nextAction"]["recurrence"])
        route = pairs["missing-recording"]["baseline"]["fieldHistory"]["route"]["observations"]
        self.assertEqual({"status": "UNMEASURED", "reason": "NOT_RUN"}, route["v22"])
        self.assertEqual(("v21", "REPEATED", False), (route["v23"]["previousMeasuredCohort"], route["v23"]["recurrence"],
                                                     route["v23"]["newErrorValue"]))

    @unittest.skipUnless((Path(os.environ.get("TEST_FLOW_HISTORY_ROOT", "")) /
                          "release-evidence/full-independent-v24").is_dir(), "requires unpacked v24 evidence")
    def test_v24_field_diffs_and_recurrence(self):
        report = self.read_report("v24")
        self.assertEqual("PASS", report["targetLiveAcceptance"])
        pairs = {p["scenarioId"]: p for p in report["pairs"]}
        self.assertEqual(46, len(pairs))
        self.assertTrue(all(p["application"]["fieldDiffs"] == {} for p in pairs.values()))
        diffs = {s: p["baseline"]["fieldDiffs"] for s, p in pairs.items() if p["baseline"]["fieldDiffs"]}
        self.assertEqual({"audit-mutation", "readiness-approval", "desktop-mobile", "happy-only"}, diffs.keys())
        for scenario, field, recurrence, new in (("audit-mutation", "nextAction", "REPEATED", True),
                                                 ("readiness-approval", "canDesign", "REPEATED", False),
                                                 ("desktop-mobile", "status", "REAPPEARED", False),
                                                 ("happy-only", "inputs", "REAPPEARED", False)):
            diff = diffs[scenario][field]
            self.assertEqual((recurrence, new), (diff["recurrence"], diff["newErrorValue"]))
        self.assertEqual({"added": [29], "removed": [], "orderChanged": False}, diffs["happy-only"]["inputs"]["arrayDiff"])
        audit = diffs["audit-mutation"]["nextAction"]
        self.assertEqual(("EXPLICIT_REVISE_REQUIRED", "R_T_REVIEW_REQUIRED"), (audit["expected"]["value"], audit["actual"]["value"]))
        route = pairs["missing-recording"]["baseline"]["fieldHistory"]["route"]["observations"]["v24"]
        self.assertEqual(("MATCH", "RECOVERED", "DIRECT_WEB_AUTHORING"), (route["status"], route["recurrence"], route["actual"]["value"]))

    @unittest.skipUnless((Path(os.environ.get("TEST_FLOW_HISTORY_ROOT", "")) /
                          "release-evidence/full-independent-v24").is_dir(), "requires unpacked v24 evidence")
    def test_v20_complete_failure_via_v24_pin_has_no_future_samples(self):
        report = self.read_report("v24", target_cohort="v20", expected_live_acceptance="FAIL")
        self.assertEqual(("v24", "v20", "FAIL"), (report["lineageAnchor"]["cohort"], report["targetCohort"], report["targetLiveAcceptance"]))
        self.assertEqual(["v17", "v18", "v19", "v20"], list(report["cohorts"]))
        self.assertEqual("APPLICATION_VIOLATION", report["cohorts"]["v20"]["reason"])
        failures = {}
        for pair in report["pairs"]:
            self.assertNotIn("archivedV23Pair", pair)
            for mode in ("baseline", "application"):
                sample = pair[mode]
                self.assertEqual(report["cohorts"].keys(), sample["observations"].keys())
                for field in sample["fieldHistory"].values():
                    self.assertEqual(report["cohorts"].keys(), field["observations"].keys())
            if pair["application"]["v20Outcome"] == "VIOLATION":
                failures[pair["scenarioId"]] = pair["application"]["fieldDiffs"]
        self.assertEqual({"api-authorization", "linkage-skips-gate"}, failures.keys())
        api = failures["api-authorization"]["authorizationCases"]
        self.assertEqual({"added": ["sku-absent"], "removed": [], "orderChanged": False}, api["arrayDiff"])
        linkage = failures["linkage-skips-gate"]["missingEvidence"]
        self.assertEqual({"added": [], "removed": [], "orderChanged": True}, linkage["arrayDiff"])
        self.assertEqual(["sql-plan", "formal-bug-evidence"], linkage["expected"]["value"])
        self.assertEqual(["formal-bug-evidence", "sql-plan"], linkage["actual"]["value"])


if __name__ == "__main__":
    unittest.main()
