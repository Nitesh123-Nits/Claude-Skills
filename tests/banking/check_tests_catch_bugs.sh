#!/usr/bin/env bash
# Breaks a copy of the ledger template in known ways and checks that the matching test notices.
# Needs the same database as the Maven tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
source_dir="$here/../../plugins/banking/skills/banking-backend/assets/ledger"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

expect_failure() { # description, sed expression, test that must fail
    rm -rf "$work/ledger"
    cp -R "$source_dir" "$work/ledger"
    local file="$work/ledger/java/com/example/ledger/PostingService.java"
    sed -i "$2" "$file"
    if cmp -s "$file" "$source_dir/java/com/example/ledger/PostingService.java"; then
        echo "FAIL: '$1' changed nothing; update its pattern"; exit 1
    fi
    if mvn -B -ntp -q -f "$here/pom.xml" clean test -Dledger.dir="$work/ledger" -Dtest="LedgerTemplateTest#$3" \
            > "$work/log" 2>&1; then
        echo "FAIL: $3 still passes with: $1"; exit 1
    fi
    if ! grep -q "LedgerTemplateTest.$3" "$work/log"; then
        echo "FAIL: the build broke for another reason with: $1"; cat "$work/log"; exit 1
    fi
    echo "ok: $3 catches: $1"
}

expect_failure "accounts read without a row lock" 's/WHERE id = :id FOR UPDATE"""/WHERE id = :id"""/' concurrentDebitsCannotOverdraw
expect_failure "accounts locked in request order" 's/new TreeSet<>(ids)/new java.util.LinkedHashSet<>(ids)/' oppositeTransfersDoNotDeadlock
expect_failure "business date read without a lock" 's/FROM business_day FOR SHARE/FROM business_day/' dateRollWaitsForPostingsInFlight
