package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperWorkflowDtos.ServiceAreaView;
import com.dosth.backend.dto.HelperWorkflowDtos.ServiceAreas;
import com.dosth.backend.service.ScheduledServiceAreaService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Self-managed future coverage is available only after SSFE is explicitly enabled. */
@RestController
@RequestMapping("/api/v1/helpers/me/service-areas")
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledServiceAreaController {
    private final ScheduledServiceAreaService service;
    public ScheduledServiceAreaController(ScheduledServiceAreaService service){this.service=service;}

    @GetMapping
    public ResponseEntity<List<ServiceAreaView>> read(Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read(auth));
    }

    @PutMapping
    public ResponseEntity<List<ServiceAreaView>> replace(Authentication auth,@Valid @RequestBody ServiceAreas request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.replace(auth,request.areas()));
    }
}
