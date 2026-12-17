package com.prjudge.repository;

import com.prjudge.domain.entity.WebhookDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, String> {
    // Atomic claim: concurrent duplicates wait for the winning transaction.
    @Modifying
    @Query(value = "INSERT INTO webhook_deliveries (delivery_id) VALUES (:id) ON CONFLICT DO NOTHING", nativeQuery = true)
    int claim(@Param("id") String deliveryId);
}
