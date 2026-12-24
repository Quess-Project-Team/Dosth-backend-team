package com.dosth.backend.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ProfileStorageProperties;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

class ProfileImageValidatorTest {

    private ProfileStorageProperties properties;
    private ProfileImageValidator validator;

    @BeforeEach
    void setUp() {
        properties = new ProfileStorageProperties();
        validator = new ProfileImageValidator(properties);
    }

    @Test
    void centerCropsNonSquareAndResizesToSquare512Png() throws Exception {
        // 800x400 image: left/right bands (0..200, 600..800) are RED, center 400x400 (200..600) is BLUE.
        BufferedImage wide = new BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = wide.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 800, 400);
        g.setColor(Color.BLUE);
        g.fillRect(200, 0, 400, 400);
        g.dispose();

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ImageIO.write(wide, "png", raw);

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "../../evil-name.exe",
                "image/png",
                raw.toByteArray()
        );

        ProfileImageValidator.ValidatedProfileImage validated = validator.validate(file);

        assertThat(validated.mediaType()).isEqualTo("image/png");
        assertThat(validated.sizeBytes()).isEqualTo(validated.bytes().length);
        assertThat(validated.sha256()).isEqualTo(ProfileImageValidator.sha256(validated.bytes()));

        BufferedImage output = ImageIO.read(new ByteArrayInputStream(validated.bytes()));
        assertThat(output.getWidth()).isEqualTo(512);
        assertThat(output.getHeight()).isEqualTo(512);

        // Corners and center must reflect the center blue crop, not the discarded red edges.
        Color center = new Color(output.getRGB(256, 256));
        Color corner = new Color(output.getRGB(10, 10));
        assertThat(center.getBlue()).isGreaterThan(200);
        assertThat(center.getRed()).isLessThan(50);
        assertThat(corner.getBlue()).isGreaterThan(200);
        assertThat(corner.getRed()).isLessThan(50);
    }

    @Test
    void validatesAlreadyReadKycBytesWithTheProfileImagePolicy() throws Exception {
        byte[] source;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(new BufferedImage(320, 640, BufferedImage.TYPE_INT_RGB), "png", output);
            source = output.toByteArray();
        }

        var validated = validator.validate(source, "image/png");
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(validated.bytes()));

        assertThat(validated.mediaType()).isEqualTo("image/png");
        assertThat(result.getWidth()).isEqualTo(512);
        assertThat(result.getHeight()).isEqualTo(512);
        assertThat(validated.sha256()).isEqualTo(ProfileImageValidator.sha256(validated.bytes()));
    }

    @Test
    void stripsJpegExifAndCommentMetadataOnReencode() throws Exception {
        BufferedImage img = new BufferedImage(600, 600, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 600, 600);
        g.dispose();

        ByteArrayOutputStream jpgOut = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", jpgOut);
        byte[] cleanJpeg = jpgOut.toByteArray();

        // Inject a JPEG COM marker (FF FE) containing sensitive EXIF/GPS-like text right after SOI (FF D8).
        byte[] secretMarkerBytes = "GPS_LAT_12.9716_LON_77.5946_DEVICE_IMEI".getBytes(StandardCharsets.US_ASCII);
        int segmentLen = secretMarkerBytes.length + 2;
        ByteArrayOutputStream withComment = new ByteArrayOutputStream();
        withComment.write(cleanJpeg, 0, 2); // SOI: FF D8
        withComment.write(0xFF);
        withComment.write(0xFE); // COM marker
        withComment.write((segmentLen >> 8) & 0xFF);
        withComment.write(segmentLen & 0xFF);
        withComment.write(secretMarkerBytes);
        withComment.write(cleanJpeg, 2, cleanJpeg.length - 2);

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "avatar.jpg",
                "image/jpeg",
                withComment.toByteArray()
        );

        ProfileImageValidator.ValidatedProfileImage validated = validator.validate(file);

        assertThat(validated.mediaType()).isEqualTo("image/png");
        String asciiOut = new String(validated.bytes(), StandardCharsets.ISO_8859_1);
        assertThat(asciiOut).doesNotContain("GPS_LAT_12.9716");
        assertThat(asciiOut).doesNotContain("DEVICE_IMEI");

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(validated.bytes()));
        assertThat(decoded.getWidth()).isEqualTo(512);
        assertThat(decoded.getHeight()).isEqualTo(512);
    }

    @Test
    void rejectsSpoofedMagicBytesAndMismatchedContentType() throws Exception {
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "png", pngOut);

        MockMultipartFile spoofedTextAsJpg = new MockMultipartFile(
                "file", "fake.jpg", "image/jpeg", "not-an-image".getBytes(StandardCharsets.UTF_8)
        );
        assertThatThrownBy(() -> validator.validate(spoofedTextAsJpg))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                    assertThat(ex.getCode()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
                });

        MockMultipartFile pngDeclaredAsJpeg = new MockMultipartFile(
                "file", "mismatch.jpg", "image/jpeg", pngOut.toByteArray()
        );
        assertThatThrownBy(() -> validator.validate(pngDeclaredAsJpeg))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    void rejectsCorruptOversizedEmptyAndExcessiveDimensionImages() throws Exception {
        byte[] corruptPng = new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 99, 1, 2, 3, 4};
        assertThatThrownBy(() -> validator.validate(new MockMultipartFile("file", "bad.png", "image/png", corruptPng)))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> validator.validate(new MockMultipartFile("file", new byte[0])))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        ByteArrayOutputStream validOut = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), "png", validOut);
        MockMultipartFile validPng = new MockMultipartFile("file", "ok.png", "image/png", validOut.toByteArray());

        properties.setMaxFileBytes(10);
        assertThatThrownBy(() -> validator.validate(validPng))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                    assertThat(ex.getCode()).isEqualTo("UPLOAD_TOO_LARGE");
                });

        properties.setMaxFileBytes(5L * 1024 * 1024);
        properties.setMaxPixels(50);
        assertThatThrownBy(() -> validator.validate(validPng))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
