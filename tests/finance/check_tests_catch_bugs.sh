#!/usr/bin/env bash
# Breaks a copy of the order template in known ways and checks that the matching test notices.
# Needs the same database as the Maven tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pom="$here/pom.xml"
template="$here/../../plugins/finance/skills/finance-backend/assets/investing"
property=template.dir
test_class=InvestingTemplateTest
source "$here/../lib/mutation.sh"
code=java/com/example/investing

expect_failure "order read without a row lock" $code/OrderService.java \
    's/WHERE id = :id FOR UPDATE"""/WHERE id = :id"""/' sameAllotmentFromManySourcesAtOnceCreditsOnce
expect_failure "late payment ignored" $code/Transition.java \
    's/case PAYMENT_FAILED, EXPIRED -> apply(REFUND_PENDING)/case PAYMENT_FAILED, EXPIRED -> ignore(from)/' \
    moneyArrivingAfterExpiryIsRefunded
expect_failure "units reserved without checking what is free" $code/RedemptionService.java \
    's/units - reserved_units >= :units/:units > 0/' \
    concurrentRedemptionsCannotOversell
expect_failure "schedulers do not lock plans" $code/SipScheduler.java \
    's/ FOR UPDATE SKIP LOCKED//' parallelSchedulersCreateEachInstalmentOnce
expect_failure "next date taken from the last date" $code/SipScheduler.java \
    's/Math.min(anchorDay, /Math.min(current.getDayOfMonth(), /' sipKeepsItsDayAcrossShortMonths
