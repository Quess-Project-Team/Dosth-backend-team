package com.dosth.backend.dto;

import java.util.List;

public record HelperDirectoryResponse(List<HelperDirectoryItemResponse> data) {

    public HelperDirectoryResponse {
        data = List.copyOf(data);
    }
}
