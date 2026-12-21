package com.dosth.backend.Controller;

import com.dosth.backend.service.ProfilePictureService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/public/helpers/{id}/profile-picture")
public class PublicHelperProfilePictureController {

    private final ProfilePictureService profilePictureService;

    public PublicHelperProfilePictureController(ProfilePictureService profilePictureService) {
        this.profilePictureService = profilePictureService;
    }

    @GetMapping
    public ResponseEntity<byte[]> read(
            @PathVariable long id,
            @RequestParam(value = "v", required = false) String version,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
            HttpServletRequest request
    ) {
        return ProfilePictureDelivery.binaryResponse(
                profilePictureService.readPublicHelper(id, version),
                ifNoneMatch,
                request,
                true
        );
    }
}
