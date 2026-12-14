package com.prjudge.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "webhook_deliveries")
public class WebhookDelivery {
    @Id
    @Column(name = "delivery_id", nullable = false, length = 128)
    private String deliveryId;

    protected WebhookDelivery() {}

    public WebhookDelivery(String deliveryId) {
        this.deliveryId = deliveryId;
    }

    public String getDeliveryId() {
        return deliveryId;
    }
}
