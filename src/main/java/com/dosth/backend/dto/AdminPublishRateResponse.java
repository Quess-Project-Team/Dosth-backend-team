package com.dosth.backend.dto;

public record AdminPublishRateResponse(
        CategoryRateHistoryDto publishedRate,
        CategoryRateHistoryDto previousRate
) {
}
