package com.sharkdelta.scanner.repository;

import com.sharkdelta.scanner.entity.SecurityAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SecurityAuditLogRepository extends JpaRepository<SecurityAuditLog, Long> {
    List<SecurityAuditLog> findTop50ByOrderByCreatedEpochMsDesc();
    List<SecurityAuditLog> findTop50ByUsernameIgnoreCaseOrderByCreatedEpochMsDesc(String username);
}
