#!/bin/sh
# Verify the durable original and an independently extracted archive before publishing.
set -eu
if [ "$#" -ne 2 ]; then
    echo "Usage: $0 ORIGINAL_EVIDENCE_ROOT RESTORED_EVIDENCE_ROOT" >&2
    exit 2
fi
original=$(cd "$1" && pwd -P)
restored=$(cd "$2" && pwd -P)
journal=release-evidence/full-independent-v24/journal.jsonl
if [ "$original" = "$restored" ] || [ "$original/$journal" -ef "$restored/$journal" ]; then
    echo "Release verification requires an independent copy of the journal." >&2
    exit 2
fi
cd "$(dirname "$0")/.."
status=0
for evidence in "$original" "$restored"; do
    "${MVN:-mvn}" -o -pl karate-ext -am -Ptest-flow-release \
        -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LiveReleaseGateTest \
        "-Dtest.flow.skill.evidenceRoot=$evidence" verify || status=$?
done
exit "$status"
