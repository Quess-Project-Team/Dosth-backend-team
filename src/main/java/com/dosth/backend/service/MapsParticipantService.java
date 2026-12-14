package com.dosth.backend.service;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MapsParticipantService {
    private final HelperWorkflowActor actors;
    public MapsParticipantService(HelperWorkflowActor actors){this.actors=actors;}
    @Transactional
    public long require(Authentication auth){return actors.operationalParticipant(auth,false).id();}
}
