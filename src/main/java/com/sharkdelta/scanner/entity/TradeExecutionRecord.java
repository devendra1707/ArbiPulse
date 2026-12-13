package com.sharkdelta.scanner.entity;

import com.sharkdelta.scanner.model.AutoTradePosition;
import com.sharkdelta.scanner.model.OptionType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "trade_executions")
public class TradeExecutionRecord {

    @Id
    @Column(length = 24)
    private String id;

    @Column(nullable = false, length = 16)
    private String mode;

    @Column(nullable = false, length = 16)
    private String asset;

    @Column(nullable = false, length = 16)
    private String expiry;

    private double strike;

    @Column(nullable = false, length = 8)
    private String optionType;

    @Column(nullable = false, length = 32)
    private String buyExchange;

    @Column(nullable = false, length = 32)
    private String sellExchange;

    private double qty;
    private double entryBuyAsk;
    private double entrySellBid;
    private double entryCostUsd;
    private double entryNetEdgeUsd;
    private double targetProfitUsd;
    private double currentSpreadUsd;
    private double pnlUsd;
    private double pnlInr;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(nullable = false, length = 32)
    private String closeReason;

    @Column(nullable = false, length = 48)
    private String openedAt;

    @Column(nullable = false, length = 48)
    private String closedAt;

    @Column(nullable = false, length = 64)
    private String operatorUsername;

    public TradeExecutionRecord() {}

    public static TradeExecutionRecord fromModel(AutoTradePosition p, String operatorUsername) {
        TradeExecutionRecord r = new TradeExecutionRecord();
        r.id = p.id();
        r.mode = p.mode();
        r.asset = p.asset();
        r.expiry = p.expiry();
        r.strike = p.strike();
        r.optionType = p.type().name();
        r.buyExchange = p.buyExchange();
        r.sellExchange = p.sellExchange();
        r.qty = p.qty();
        r.entryBuyAsk = p.entryBuyAsk();
        r.entrySellBid = p.entrySellBid();
        r.entryCostUsd = p.entryCostUsd();
        r.entryNetEdgeUsd = p.entryNetEdgeUsd();
        r.targetProfitUsd = p.targetProfitUsd();
        r.currentSpreadUsd = p.currentSpreadUsd();
        r.pnlUsd = p.unrealizedPnlUsd();
        r.pnlInr = p.unrealizedPnlInr();
        r.status = p.status();
        r.closeReason = p.closeReason();
        r.openedAt = p.openedAt();
        r.closedAt = p.closedAt();
        r.operatorUsername = operatorUsername != null ? operatorUsername : "system";
        return r;
    }

    public AutoTradePosition toModel() {
        return new AutoTradePosition(
                id, mode, asset, expiry, strike, OptionType.valueOf(optionType),
                buyExchange, sellExchange, qty, entryBuyAsk, entrySellBid,
                entryCostUsd, entryNetEdgeUsd, targetProfitUsd, currentSpreadUsd,
                pnlUsd, pnlInr, status, closeReason, openedAt, closedAt
        );
    }

    public String getId() { return id; }
    public String getStatus() { return status; }
}
