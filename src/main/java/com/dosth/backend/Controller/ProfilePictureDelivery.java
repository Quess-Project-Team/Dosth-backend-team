package com.dosth.backend.Controller;

import com.dosth.backend.dto.ProfilePictureResponse;
import com.dosth.backend.service.ProfilePictureService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** Shared HTTP response formatting for authenticated and public profile picture delivery. */
final class ProfilePictureDelivery {

    private static final String PRIVATE_CACHE = "private, max-age=0, must-revalidate";
    private static final String PUBLIC_CACHE = "public, max-age=0, must-revalidate";

    private ProfilePictureDelivery() {
    }

    static ResponseEntity<ProfilePictureResponse> uploadResponse(ProfilePictureService.UploadResult result) {
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(result.response());
    }

    static ResponseEntity<byte[]> binaryResponse(
            ProfilePictureService.Delivery image,
            String ifNoneMatch,
            HttpServletRequest request,
            boolean isPublic
    ) {
        String tag = "\"" + image.sha256() + "\"";
        boolean unchanged = ifNoneMatch != null && Arrays.stream(ifNoneMatch.split(","))
                .map(String::strip)
                .anyMatch(token -> token.equals("*") || token.equals(tag) || token.equals("W/" + tag));
        String cacheHeader = isPublic ? PUBLIC_CACHE : PRIVATE_CACHE;

        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(unchanged ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
                .eTag(tag)
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", cacheHeader);

        if (unchanged) {
            return builder.build();
        }
        builder.contentType(MediaType.parseMediaType(image.mediaType()))
                .contentLength(image.bytes().length);
        return "HEAD".equalsIgnoreCase(request.getMethod())
                ? builder.build()
                : builder.body(image.bytes());
    }
}
