package com.dosth.backend.Controller;

import com.dosth.backend.service.BookingAssignmentLifecycle;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/bookings")
@ConditionalOnProperty(name="helper.workflows.lifecycle.enabled",havingValue="true")
public class AdminCancellationEvidenceController {
    private final BookingAssignmentLifecycle lifecycle;
    public AdminCancellationEvidenceController(BookingAssignmentLifecycle lifecycle){this.lifecycle=lifecycle;}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Evidence(@NotNull @Min(0) Integer expectedGeneration,
            @NotBlank @Pattern(regexp="PLATFORM_FAILURE|HELPER_UNAVAILABLE") String reason,@NotBlank @Size(max=500) String justification){}
    @PostMapping("/{id}/cancellation-waivers")
    public ResponseEntity<?> verify(Authentication auth,@PathVariable long id,@Valid @RequestBody Evidence evidence){
        lifecycle.verifyWaiver(auth,id,evidence.expectedGeneration(),evidence.reason(),evidence.justification());
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(Map.of("status","VERIFIED"));
    }
}
