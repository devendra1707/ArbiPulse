package com.sharkdelta.scanner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "bot_user_states")
public class BotUserStateEntity {

    @Id
    @Column(length = 64)
    private String username;

    private boolean active;

    @Column(nullable = false, length = 16)
    private String mode = "PAPER";

    private double walletBalanceUsd;
    private double minNetEdgeUsd;
    private double minDiffPct;
    private int maxOpenPositions;
    private double maxCapitalPerTradeUsd;
    private double takeProfitPct;
    private double maxLossUsd;
    private double adaptiveDiffPenaltyPct;

    @Column(nullable = false, length = 48)
    private String updatedAtIst = "";

    public BotUserStateEntity() {}

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public double getWalletBalanceUsd() { return walletBalanceUsd; }
    public void setWalletBalanceUsd(double walletBalanceUsd) { this.walletBalanceUsd = walletBalanceUsd; }
    public double getMinNetEdgeUsd() { return minNetEdgeUsd; }
    public void setMinNetEdgeUsd(double minNetEdgeUsd) { this.minNetEdgeUsd = minNetEdgeUsd; }
    public double getMinDiffPct() { return minDiffPct; }
    public void setMinDiffPct(double minDiffPct) { this.minDiffPct = minDiffPct; }
    public int getMaxOpenPositions() { return maxOpenPositions; }
    public void setMaxOpenPositions(int maxOpenPositions) { this.maxOpenPositions = maxOpenPositions; }
    public double getMaxCapitalPerTradeUsd() { return maxCapitalPerTradeUsd; }
    public void setMaxCapitalPerTradeUsd(double maxCapitalPerTradeUsd) { this.maxCapitalPerTradeUsd = maxCapitalPerTradeUsd; }
    public double getTakeProfitPct() { return takeProfitPct; }
    public void setTakeProfitPct(double takeProfitPct) { this.takeProfitPct = takeProfitPct; }
    public double getMaxLossUsd() { return maxLossUsd; }
    public void setMaxLossUsd(double maxLossUsd) { this.maxLossUsd = maxLossUsd; }
    public double getAdaptiveDiffPenaltyPct() { return adaptiveDiffPenaltyPct; }
    public void setAdaptiveDiffPenaltyPct(double adaptiveDiffPenaltyPct) { this.adaptiveDiffPenaltyPct = adaptiveDiffPenaltyPct; }
    public String getUpdatedAtIst() { return updatedAtIst; }
    public void setUpdatedAtIst(String updatedAtIst) { this.updatedAtIst = updatedAtIst; }
}
