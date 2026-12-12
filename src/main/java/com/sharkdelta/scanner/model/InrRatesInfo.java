package com.sharkdelta.scanner.model;

public record InrRatesInfo(
        double delta,
        double bybit,
        double shark,
        double coinswitch,
        String sourceLabel
) {}
