package com.sharkdelta.scanner.model;

public enum OptionType {
    CALL("Call"),
    PUT("Put");

    private final String label;

    OptionType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
