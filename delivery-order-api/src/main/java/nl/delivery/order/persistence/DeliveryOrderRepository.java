package nl.delivery.order.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeliveryOrderRepository extends JpaRepository<DeliveryOrderEntity, UUID> {}
