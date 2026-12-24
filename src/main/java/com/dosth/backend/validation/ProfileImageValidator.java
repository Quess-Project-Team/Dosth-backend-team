package com.dosth.backend.validation;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ProfileStorageProperties;
import com.dosth.backend.dto.ApiFieldError;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validates, center-crops to square, resizes to 512x512, and re-encodes profile uploads
 * onto a clean PNG buffer so EXIF/GPS metadata and embedded payloads are removed.
 */
@Component
public class ProfileImageValidator {

    private static final byte[] PNG_MAGIC = new byte[] {
        (byte) 137, 80, 78, 71, 13, 10, 26, 10
    };

    public record ValidatedProfileImage(byte[] bytes, String mediaType, String sha256, long sizeBytes) {
        @Override
        public String toString() {
            return "ValidatedProfileImage[mediaType=" + mediaType + ", sizeBytes=" + sizeBytes + "]";
        }
    }

    private final ProfileStorageProperties properties;

    public ProfileImageValidator(ProfileStorageProperties properties) {
        this.properties = properties;
    }

    public ValidatedProfileImage validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw invalid("A nonempty image file is required");
        }
        long maxBytes = properties.getMaxFileBytes();
        if (file.getSize() > maxBytes) {
            throw tooLarge("Profile picture exceeds configured size limit");
        }

        byte[] source;
        try (InputStream input = file.getInputStream()) {
            source = input.readNBytes(Math.toIntExact(maxBytes + 1));
        } catch (IOException e) {
            throw invalid("Image upload could not be read");
        }
        if (source.length == 0) {
            throw invalid("A nonempty image file is required");
        }
        if (source.length > maxBytes) {
            throw tooLarge("Profile picture exceeds configured size limit");
        }

        return validate(source, file.getContentType());
    }

    /** Validates trusted in-process image bytes with the same limits used by profile uploads. */
    public ValidatedProfileImage validate(byte[] source, String declaredType) {
        long maxBytes = properties.getMaxFileBytes();
        if (source == null || source.length == 0) {
            throw invalid("A nonempty image file is required");
        }
        if (source.length > maxBytes) {
            throw tooLarge("Profile picture exceeds configured size limit");
        }

        boolean png = source.length >= PNG_MAGIC.length
                && Arrays.equals(Arrays.copyOf(source, PNG_MAGIC.length), PNG_MAGIC);
        boolean jpeg = source.length >= 3
                && (source[0] & 255) == 255
                && (source[1] & 255) == 216
                && (source[2] & 255) == 255;

        String expectedType = png ? "image/png" : jpeg ? "image/jpeg" : null;
        declaredType = normalizeMediaType(declaredType);
        if (expectedType == null
                || !expectedType.equalsIgnoreCase(declaredType)
                || !isAllowedType(expectedType)) {
            throw new ApiException(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "UNSUPPORTED_MEDIA_TYPE",
                    "Use a genuine PNG or JPEG image with matching Content-Type",
                    List.of(new ApiFieldError("file", "Only PNG and JPEG images are accepted"))
            );
        }

        byte[] normalized = normalizeAndCrop(source, png, maxBytes);
        return new ValidatedProfileImage(normalized, "image/png", sha256(normalized), normalized.length);
    }

    private byte[] normalizeAndCrop(byte[] source, boolean png, long maxBytes) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw invalid("Image content is invalid");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                String format = Objects.toString(reader.getFormatName(), "").toLowerCase(Locale.ROOT);
                boolean formatMatches = (png && "png".equals(format))
                        || (!png && Set.of("jpeg", "jpg").contains(format));
                if (!formatMatches) {
                    throw invalid("Image signature does not match decoded format");
                }

                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1
                        || width > properties.getMaxWidth()
                        || height > properties.getMaxHeight()
                        || (long) width * height > properties.getMaxPixels()) {
                    throw invalid("Image dimensions exceed configured limits");
                }

                BufferedImage decoded = reader.read(0);
                if (decoded == null) {
                    throw invalid("Image content cannot be decoded");
                }
                return encodeSquarePng(decoded, width, height, maxBytes);
            } finally {
                reader.dispose();
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw invalid("Image content cannot be decoded");
        }
    }

    private byte[] encodeSquarePng(BufferedImage decoded, int width, int height, long maxBytes) throws IOException {
        int side = Math.min(width, height);
        int cropX = (width - side) / 2;
        int cropY = (height - side) / 2;
        int target = properties.getOutputSize();

        BufferedImage output = new BufferedImage(target, target, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = output.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(
                    decoded,
                    0, 0, target, target,
                    cropX, cropY, cropX + side, cropY + side,
                    null
            );
        } finally {
            graphics.dispose();
            decoded.flush();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(output, "png", out)) {
                throw invalid("Image cannot be normalized");
            }
        } finally {
            output.flush();
        }
        byte[] result = out.toByteArray();
        if (result.length > maxBytes) {
            throw tooLarge("Normalized profile picture exceeds configured size limit");
        }
        return result;
    }

    private boolean isAllowedType(String expectedType) {
        return properties.getAllowedMediaTypes().stream()
                .anyMatch(allowed -> allowed.equalsIgnoreCase(expectedType));
    }

    private static String normalizeMediaType(String raw) {
        if (raw == null) {
            return "";
        }
        int semicolon = raw.indexOf(';');
        String base = semicolon >= 0 ? raw.substring(0, semicolon) : raw;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                message,
                List.of(new ApiFieldError("file", message))
        );
    }

    private static ApiException tooLarge(String message) {
        return new ApiException(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "UPLOAD_TOO_LARGE",
                message,
                List.of(new ApiFieldError("file", message))
        );
    }
}
