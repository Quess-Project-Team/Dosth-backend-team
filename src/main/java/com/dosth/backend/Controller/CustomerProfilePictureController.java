package com.dosth.backend.Controller;

import com.dosth.backend.dto.ProfilePictureResponse;
import com.dosth.backend.service.ProfilePictureService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/customers/me/profile-picture")
public class CustomerProfilePictureController {

    private final ProfilePictureService profilePictureService;

    public CustomerProfilePictureController(ProfilePictureService profilePictureService) {
        this.profilePictureService = profilePictureService;
    }

    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProfilePictureResponse> upload(
            @AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") MultipartFile file
    ) {
        return ProfilePictureDelivery.uploadResponse(profilePictureService.uploadCustomer(jwt, file));
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(@AuthenticationPrincipal Jwt jwt) {
        profilePictureService.removeCustomer(jwt);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public ResponseEntity<byte[]> read(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
            HttpServletRequest request
    ) {
        return ProfilePictureDelivery.binaryResponse(
                profilePictureService.readCustomer(jwt),
                ifNoneMatch,
                request,
                false
        );
    }
}
