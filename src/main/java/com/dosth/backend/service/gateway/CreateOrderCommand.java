package com.dosth.backend.service.gateway;

import java.util.Map;

public record CreateOrderCommand(
        String receipt,
        long amountPaise,
        String currency,
        Map<String, Object> notes
) {
    public CreateOrderCommand {
        if (receipt != null && receipt.length() > 40) {
            receipt = receipt.substring(0, 40);
        }
    }
}
