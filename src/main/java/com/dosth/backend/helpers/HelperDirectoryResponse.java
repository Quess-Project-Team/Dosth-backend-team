package com.dosth.backend.helpers;

import java.util.List;

public record HelperDirectoryResponse(List<HelperDirectoryItemResponse> data) {

    public HelperDirectoryResponse {
        data = List.copyOf(data);
    }
}
