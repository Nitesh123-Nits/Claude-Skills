#!/usr/bin/env bash
# Breaks a copy of the ledger template in known ways and checks that the matching test notices.
# Needs the same database as the Maven tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pom="$here/pom.xml"
template="$here/../../plugins/banking/skills/banking-backend/assets/ledger"
property=ledger.dir
test_class=LedgerTemplateTest
source "$here/../lib/mutation.sh"
posting=java/com/example/ledger/PostingService.java

expect_failure "accounts read without a row lock" $posting \
    's/WHERE id = :id FOR UPDATE"""/WHERE id = :id"""/' concurrentDebitsCannotOverdraw
expect_failure "accounts locked in request order" $posting \
    's/new TreeSet<>(ids)/new java.util.LinkedHashSet<>(ids)/' oppositeTransfersDoNotDeadlock
expect_failure "business date read without a lock" $posting \
    's/FROM business_day FOR SHARE/FROM business_day/' dateRollWaitsForPostingsInFlight
