package com.dosth.backend.service;

import com.dosth.backend.dto.HelperWorkflowDtos.Event;

/** Provider adapter boundary. eventId must be used as a provider/client deduplication key. */
public interface HelperPushGateway {
    String send(String deviceToken,Event event)throws Exception;
}
