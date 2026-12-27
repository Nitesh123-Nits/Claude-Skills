#!/usr/bin/env bash
# Breaks a copy of the parcel template in known ways and checks that the matching test notices.
# Needs the same database as the Maven tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pom="$here/pom.xml"
template="$here/../../plugins/delivery/skills/delivery-backend/assets/parcels"
property=template.dir
test_class=ParcelTemplateTest
source "$here/../lib/mutation.sh"
code=java/com/example/parcels

expect_failure "parcel read without a row lock" $code/ParcelService.java \
    's/FROM parcel WHERE id = :id FOR UPDATE/FROM parcel WHERE id = :id/' sameScanUploadedManyTimesCountsOnce
expect_failure "scans applied in order of arrival" $code/ParcelService.java \
    's/occurredAt.isBefore(parcel.lastEventAt())/false/' lateScansAreKeptButDoNotMoveTheParcelBack
expect_failure "device clock trusted" $code/ParcelService.java \
    's/scan.occurredAt().isAfter(receivedAt.plus(CLOCK_TOLERANCE)) ? receivedAt : //' deviceClockAheadDoesNotBlockLaterScans
expect_failure "courier load counted without a lock" $code/DispatchService.java \
    's/FROM courier WHERE id = :id FOR UPDATE/FROM courier WHERE id = :id/' courierIsNeverOverloaded
expect_failure "parcel offered without its lock" $code/DispatchService.java \
    's/SELECT status FROM parcel WHERE id = :id FOR UPDATE/SELECT status FROM parcel WHERE id = :id/' \
    deliveryRacingAnOfferLeavesNoOpenJob
expect_failure "positions stored in order of arrival" $code/PositionService.java \
    's/WHERE excluded.recorded_at > current.recorded_at/WHERE true/' positionNeverJumpsBack
