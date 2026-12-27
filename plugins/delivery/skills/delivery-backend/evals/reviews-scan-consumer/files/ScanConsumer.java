package com.example.tracking;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class ScanConsumer {

    private final ShipmentRepository shipments;
    private final CodLedgerRepository codLedger;
    private final NotificationClient notifications;

    public ScanConsumer(ShipmentRepository shipments, CodLedgerRepository codLedger,
                        NotificationClient notifications) {
        this.shipments = shipments;
        this.codLedger = codLedger;
        this.notifications = notifications;
    }

    @KafkaListener(topics = "scans", concurrency = "6")
    public void onScan(ScanEvent event) {
        Shipment shipment = shipments.findByAwb(event.getAwb());
        shipment.setStatus(event.getStatus());
        shipment.setUpdatedAt(event.getScannedAt());
        if ("ATTEMPT_FAILED".equals(event.getStatus())) {
            shipment.setAttempts(shipment.getAttempts() + 1);
        }
        if ("DELIVERED".equals(event.getStatus()) && shipment.getCodAmount() > 0) {
            codLedger.save(new CodEntry(event.getCourierId(), shipment.getAwb(), event.getCollectedAmount()));
        }
        shipments.save(shipment);
        notifications.sendStatus(shipment.getCustomerPhone(), event.getStatus());
    }
}
