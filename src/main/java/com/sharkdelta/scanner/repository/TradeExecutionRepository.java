package com.sharkdelta.scanner.repository;

import com.sharkdelta.scanner.entity.TradeExecutionRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TradeExecutionRepository extends JpaRepository<TradeExecutionRecord, String> {
    List<TradeExecutionRecord> findByStatusOrderByOpenedAtDesc(String status);
    List<TradeExecutionRecord> findTop200ByStatusOrderByClosedAtDesc(String status);
    List<TradeExecutionRecord> findByOperatorUsernameIgnoreCaseAndStatusOrderByOpenedAtDesc(String operatorUsername, String status);
    List<TradeExecutionRecord> findTop50ByOperatorUsernameIgnoreCaseAndStatusOrderByClosedAtDesc(String operatorUsername, String status);
}
