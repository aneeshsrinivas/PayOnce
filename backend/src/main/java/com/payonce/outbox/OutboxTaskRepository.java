package com.payonce.outbox;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxTaskRepository extends JpaRepository<OutboxTaskEntity, UUID> {
}
