import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import test_flow_history as history


class HistoryTest(unittest.TestCase):
    def test_counts_only_complete_matching_modes_oracles_and_ordered_requests(self):
        slot = "image-injection/baseline"
        key = {"mode": "baseline", "oracleDigest": "original", "requestDigests": ["first", "pixels"]}
        target = {"outcome": "PASS", "ordinals": [21, 22], "requestIdentity": key}
        cohorts = {"v23": {slot: target}, "prior": {slot: {**target, "outcome": "VIOLATION"}},
                   "absent": {}, "partial": {slot: {"outcome": "INCOMPLETE", "ordinals": [1]}}}
        for name, change in (("oracle", {"oracleDigest": "other"}), ("mode", {"mode": "application"}),
                             ("image", {"requestDigests": ["first", "other pixels"]}),
                             ("order", {"requestDigests": ["pixels", "first"]}),
                             ("length", {"requestDigests": ["first"]})):
            cohorts[name] = {slot: {**target, "requestIdentity": {**key, **change}}}
        result = history._history(slot, cohorts)
        self.assertEqual((2, 1), (result["sameRequestSampleCount"], result["sameRequestViolationCount"]))
        observations = result["observations"]
        self.assertEqual("NOT_RUN", observations["absent"]["status"])
        self.assertEqual("INCOMPLETE", observations["partial"]["status"])
        for name in ("oracle", "mode", "image", "order", "length"):
            self.assertEqual("DIFFERENT_REQUEST", observations[name]["status"])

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
            info, slots, pairs = history._cohort(root, events, "test-pin")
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


class MonthlyHistoryTest(unittest.TestCase):
    """Small on-disk cohorts with separate pins, receipts and terminal snapshots."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.output = self.root / "report.json"
        self.evidence = self.root / "release-evidence"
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
            identity = {"endpoint": "fixture", "model": "model", "requestProfile": "profile", "wireProtocol": "protocol"}
            events = [{"type": "HEADER", "identity": identity, "operationVersion": directory.name,
                       "lineage": {**self.lineage, "operationVersion": directory.name}, "buildDigest": version}]
            if number >= 23:
                at = "2026-11-30T23:59:59.100Z" if number == 23 else "2026-12-01T00:00:00Z"
                for ordinal, mode in enumerate(("baseline", "application"), start=number * 2):
                    events.extend(self.completed_slot(directory, identity, mode, ordinal, at))
                pair = {"scenarioId": "case", "comparison": "BASELINE_VIOLATION_APPLICATION_PASS",
                        "marginalEffectDemonstrated": number == 23}
                snapshot = directory / "snapshot.json"
                snapshot.write_text(json.dumps({"operationVersion": directory.name, "kind": "LIVE_GATE", "status": "PASS",
                                                "currentGateComplete": True, "liveAcceptance": "PASS", "pairs": [pair]}))
                events.append({"type": "FULL_TERMINAL", "snapshotPath": snapshot.name, "claimDigest": claim_hash,
                               "snapshotDigest": history._sha(snapshot.read_bytes())})
            journal = directory / "journal.jsonl"
            journal.write_text("".join(json.dumps(event) + "\n" for event in events))
            self.pins[version] = history._sha(journal.read_bytes())
            suffix = "PrefixJournalSha256" if number == 21 else "JournalSha256"
            self.lineage[version + suffix] = self.pins[version]
        self.enterContext(patch.object(history, "V23_JOURNAL", self.pins["v23"]))
        self.enterContext(patch.dict(history.PREFIX_CLAIMS, prefix_claims))

    @staticmethod
    def completed_slot(directory, identity, mode, ordinal, at):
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
                  "scenarioVersion": "s", "scenarioDigest": "s", "oracleVersion": "o", "oracleDigest": "o",
                  "envelopePath": record_path.name, "outcome": "VIOLATION" if mode == "baseline" else "PASS"}
        for name in ("systemPrompt", "transcript", "observation", "output"):
            artifact = directory / f"{mode}-{name}.txt"
            artifact.write_text(name)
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
        same = {"outcome": "PASS", "requestIdentity": {"requestDigests": ["current"]}, "ordinals": [1],
                "completedAt": "2026-12-01T00:00:00Z"}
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
                         "full-independent-v24/snapshot.json"):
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
    def test_v23_pairs_and_interrupted_history(self):
        root = Path(os.environ["TEST_FLOW_HISTORY_ROOT"])
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "history.json"
            history.write_history(root, output)
            report = json.loads(output.read_bytes())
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


if __name__ == "__main__":
    unittest.main()
