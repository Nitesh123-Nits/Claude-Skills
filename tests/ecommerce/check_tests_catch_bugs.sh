#!/usr/bin/env bash
# Breaks a copy of the shop template in known ways and checks that the matching test notices.
# Needs the same database as the Maven tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pom="$here/pom.xml"
template="$here/../../plugins/ecommerce/skills/ecommerce-backend/assets/shop"
property=template.dir
test_class=ShopTemplateTest
source "$here/../lib/mutation.sh"
code=java/com/example/shop

expect_failure "stock reserved without checking what is free" $code/OrderService.java \
    's/on_hand - reserved >= :quantity/:quantity > 0/' flashSaleNeverOversells
expect_failure "stock locked in basket order" $code/OrderService.java \
    's/lines = new TreeMap<>()/lines = new java.util.LinkedHashMap<>()/' basketsInAnyOrderDoNotDeadlock
expect_failure "payment ignores the order lock" $code/OrderService.java \
    's/ FROM shop_order WHERE id = :id FOR UPDATE/ FROM shop_order WHERE id = :id/' paymentRacingExpiryEndsInExactlyOneWay
expect_failure "refund rounded for each piece" $code/ReturnService.java \
    's/Allocation.portion(line.paidMinor(), returnedAfter, line.quantity())/Allocation.portion(line.paidMinor(), quantity, line.quantity())/; s/- Allocation.portion(line.paidMinor(), line.returned(), line.quantity())/- 0/' \
    returningPieceByPieceGivesBackExactlyWhatWasPaid
expect_failure "prior price misses the price already in force" $code/PriceBook.java \
    's/effective_from >= coalesce(/effective_from >= greatest(:start, /' priorPriceIsTheLowestInForceDuringThePeriod
