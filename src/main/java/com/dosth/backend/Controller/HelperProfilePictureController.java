package com.dosth.backend.Controller;

import com.dosth.backend.service.ProfilePictureService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/helpers/me/profile-picture")
public class HelperProfilePictureController {

    private final ProfilePictureService profilePictureService;

    public HelperProfilePictureController(ProfilePictureService profilePictureService) {
        this.profilePictureService = profilePictureService;
    }

    @GetMapping
    public ResponseEntity<byte[]> read(
            Authentication authentication,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
            HttpServletRequest request
    ) {
        return ProfilePictureDelivery.binaryResponse(
                profilePictureService.readHelper(authentication),
                ifNoneMatch,
                request,
                false
        );
    }
}
