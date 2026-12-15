package com.prjudge.repository;

import com.prjudge.domain.entity.WebhookDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, String> {
    // A plain INSERT forces the primary-key claim before any ingestion side effects.
    @Modifying
    @Query(value = "INSERT INTO webhook_deliveries (delivery_id) VALUES (:id)", nativeQuery = true)
    int claim(@Param("id") String deliveryId);
}
