package com.dosth.backend.Controller;

import com.dosth.backend.dto.ProfilePictureResponse;
import com.dosth.backend.service.ProfilePictureService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/helpers/me/profile-picture")
public class HelperProfilePictureController {

    private final ProfilePictureService profilePictureService;

    public HelperProfilePictureController(ProfilePictureService profilePictureService) {
        this.profilePictureService = profilePictureService;
    }

    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProfilePictureResponse> upload(
            Authentication authentication,
            @RequestPart("file") MultipartFile file
    ) {
        return ProfilePictureDelivery.uploadResponse(profilePictureService.uploadHelper(authentication, file));
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(Authentication authentication) {
        profilePictureService.removeHelper(authentication);
        return ResponseEntity.noContent().build();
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
