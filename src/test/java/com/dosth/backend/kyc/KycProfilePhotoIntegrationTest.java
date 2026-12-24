package com.dosth.backend.kyc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.KycApplicationResponse;
import com.dosth.backend.dto.KycCategorySelectionRequest;
import com.dosth.backend.dto.KycDecisionRequest;
import com.dosth.backend.dto.KycDraftPatchRequest;
import com.dosth.backend.dto.KycReviewRequest;
import com.dosth.backend.entity.KycApplicationStatus;
import com.dosth.backend.entity.KycDocumentStatus;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.KycApplicationService;
import com.dosth.backend.service.KycDocumentService;
import com.dosth.backend.service.KycReviewService;
import com.dosth.backend.service.KycSubmissionService;
import com.dosth.backend.service.ProfilePictureService;
import com.dosth.backend.storage.ProfileImageStorage;
import com.dosth.backend.dto.ProfilePictureUrls;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "kyc.profile-photo.require-for-new-applications=true")
@Transactional
class KycProfilePhotoIntegrationTest {

    private static final Path ROOT = Path.of("target", "kyc-profile-photo-" + UUID.randomUUID())
            .toAbsolutePath().normalize();

    @DynamicPropertySource
    static void storageRoots(DynamicPropertyRegistry registry) {
        registry.add("kyc.storage.root", () -> ROOT.resolve("kyc").toString());
        registry.add("profile.storage.root", () -> ROOT.resolve("profile-pictures").toString());
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired KycApplicationService applications;
    @Autowired KycDocumentService documents;
    @Autowired KycSubmissionService submissions;
    @Autowired KycReviewService reviews;
    @Autowired ProfilePictureService pictures;
    @Autowired HelperEligibilityService eligibility;
    @MockitoSpyBean ProfileImageStorage profileStorage;

    @AfterAll
    static void removeTestStorage() throws Exception {
        if (Files.exists(ROOT)) {
            try (var paths = Files.walk(ROOT)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void newApplicationRequiresPhotoAndApprovalPromotesTheReviewedPortrait() throws Exception {
        Fixture fixture = draft(false);
        assertThat(jdbc.queryForObject("SELECT profile_photo_required FROM helper_kyc_applications WHERE helper_id=?",
                Boolean.class, fixture.helperId())).isTrue();

        assertThatThrownBy(() -> submissions.submit(fixture.helper(), applications.own(fixture.helper()).version()))
                .isInstanceOfSatisfying(KycException.class, error ->
                        assertThat(error.errors()).containsKey("documents.PROFILE_PHOTO"));

        var withPhoto = documents.upload(fixture.helper(), KycDocumentType.PROFILE_PHOTO,
                applications.own(fixture.helper()).version(), LocalKycDocumentStorageTest.image());
        var submitted = submissions.submit(fixture.helper(), withPhoto.applicationVersion());
        var profileDocument = submitted.documents().stream()
                .filter(document -> document.documentType() == KycDocumentType.PROFILE_PHOTO)
                .findFirst().orElseThrow();
        assertThat(submitted.documents()).hasSize(5);
        assertThat(jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",
                String.class, fixture.helperId())).isNull();

        var detail = reviews.detail(fixture.admin(), fixture.helperId());
        assertThat(detail.documents()).extracting(document -> document.documentType())
                .contains(KycDocumentType.PROFILE_PHOTO);
        var reviewing = reviews.start(fixture.admin(), fixture.helperId(),
                new KycReviewRequest(submitted.version(), submitted.submissionNumber()));
        var approved = reviews.decide(fixture.admin(), fixture.helperId(), decision(reviewing, null));

        assertThat(approved.status()).isEqualTo(KycApplicationStatus.APPROVED);
        assertThat(eligibility.check(fixture.helperId()).eligible()).isTrue();
        Map<String, Object> photo = jdbc.queryForMap("""
                SELECT photo_object_key,photo_media_type,photo_size_bytes,photo_sha256
                FROM helper_profiles WHERE user_id=?
                """, fixture.helperId());
        String key = (String) photo.get("photo_object_key");
        assertThat(key).startsWith("helpers/" + fixture.helperId() + "/");
        assertThat(photo.get("photo_media_type")).isEqualTo("image/png");
        assertThat(profileStorage.exists(key)).isTrue();
        var delivered = pictures.readPublicHelper(fixture.helperId(),
                ProfilePictureUrls.versionToken((String) photo.get("photo_sha256")));
        assertThat(delivered.mediaType()).isEqualTo("image/png");
        assertThat(delivered.bytes()).isNotEmpty();

        try (var privateCopy = documents.adminContent(fixture.admin(), fixture.helperId(), profileDocument.documentId()).input()) {
            assertThat(privateCopy.readAllBytes()).isNotEmpty();
        }
    }

    @Test
    void migratedInProgressFourDocumentApplicationCanStillBeApproved() {
        Fixture fixture = draft(false);
        jdbc.update("UPDATE helper_kyc_applications SET profile_photo_required=false WHERE helper_id=?", fixture.helperId());
        var submitted = submissions.submit(fixture.helper(), applications.own(fixture.helper()).version());
        assertThat(submitted.documents()).hasSize(4);
        var reviewing = reviews.start(fixture.admin(), fixture.helperId(),
                new KycReviewRequest(submitted.version(), submitted.submissionNumber()));
        var approved = reviews.decide(fixture.admin(), fixture.helperId(), decision(reviewing, null));

        assertThat(approved.status()).isEqualTo(KycApplicationStatus.APPROVED);
        assertThat(eligibility.check(fixture.helperId()).eligible()).isTrue();
        assertThat(jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",
                String.class, fixture.helperId())).isNull();
    }

    @Test
    void rejectedProfilePhotoStaysPrivate() {
        Fixture fixture = draft(true);
        var submitted = submissions.submit(fixture.helper(), applications.own(fixture.helper()).version());
        var portraitId = submitted.documents().stream()
                .filter(document -> document.documentType() == KycDocumentType.PROFILE_PHOTO)
                .findFirst().orElseThrow().documentId();
        var reviewing = reviews.start(fixture.admin(), fixture.helperId(),
                new KycReviewRequest(submitted.version(), submitted.submissionNumber()));

        var rejected = reviews.decide(fixture.admin(), fixture.helperId(), decision(reviewing, portraitId));

        assertThat(rejected.status()).isEqualTo(KycApplicationStatus.REJECTED);
        assertThat(jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",
                String.class, fixture.helperId())).isNull();
        assertThatThrownBy(() -> pictures.readPublicHelper(fixture.helperId(), "missing"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void legacyRejectedApplicationCanResubmitAfterAddingTheNewRequiredPhoto() {
        Fixture fixture = draft(false);
        jdbc.update("UPDATE helper_kyc_applications SET profile_photo_required=false WHERE helper_id=?", fixture.helperId());
        var submitted = submissions.submit(fixture.helper(), applications.own(fixture.helper()).version());
        var reviewing = reviews.start(fixture.admin(), fixture.helperId(),
                new KycReviewRequest(submitted.version(), submitted.submissionNumber()));
        long rejectedId = reviewing.documents().getFirst().documentId();
        var rejected = reviews.decide(fixture.admin(), fixture.helperId(), decision(reviewing, rejectedId));
        var replacement = documents.upload(fixture.helper(), reviewing.documents().getFirst().documentType(),
                rejected.version(), LocalKycDocumentStorageTest.image());

        assertThatThrownBy(() -> submissions.submit(fixture.helper(), replacement.applicationVersion()))
                .isInstanceOfSatisfying(KycException.class, error ->
                        assertThat(error.errors()).containsKey("documents.PROFILE_PHOTO"));
        var photo = documents.upload(fixture.helper(), KycDocumentType.PROFILE_PHOTO,
                applications.own(fixture.helper()).version(), LocalKycDocumentStorageTest.image());
        var resubmitted = submissions.submit(fixture.helper(), photo.applicationVersion());

        assertThat(resubmitted.submissionNumber()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT profile_photo_required FROM helper_kyc_applications WHERE helper_id=?",
                Boolean.class, fixture.helperId())).isTrue();
    }

    @Test
    void promotionFailureKeepsExistingProfileAndLeavesKycInReview() {
        Fixture fixture = draft(true);
        pictures.uploadHelper(fixture.helper(), previousPhoto());
        String previousKey = jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",
                String.class, fixture.helperId());
        var submitted = submissions.submit(fixture.helper(), applications.own(fixture.helper()).version());
        var reviewing = reviews.start(fixture.admin(), fixture.helperId(),
                new KycReviewRequest(submitted.version(), submitted.submissionNumber()));

        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PROFILE_STORAGE_UNAVAILABLE", "Synthetic storage failure"))
                .when(profileStorage).put(anyString(), any(byte[].class));

        assertThatThrownBy(() -> reviews.decide(fixture.admin(), fixture.helperId(), decision(reviewing, null)))
                .isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM helper_kyc_applications WHERE helper_id=?",
                String.class, fixture.helperId())).isEqualTo("IN_REVIEW");
        assertThat(jdbc.queryForObject("SELECT photo_object_key FROM helper_profiles WHERE user_id=?",
                String.class, fixture.helperId())).isEqualTo(previousKey);
        assertThat(profileStorage.exists(previousKey)).isTrue();
    }

    private Fixture draft(boolean withPhoto) {
        long helperId = KycFixtures.user(jdbc, "HELPER", "ACTIVE");
        long adminId = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        var helper = KycFixtures.auth(helperId, "HELPER");
        var admin = KycFixtures.auth(adminId, "ADMIN");
        applications.own(helper);
        var saved = applications.save(helper, new KycDraftPatchRequest(0, Map.of(
                "full_legal_name", "Synthetic Legal Name", "date_of_birth", "1995-01-01",
                "address_line1", "Synthetic Street", "city", "Test City", "state", "Test State", "pin_code", "560001")));
        applications.saveCategories(helper, new KycCategorySelectionRequest(saved.version(), List.of(KycFixtures.category(jdbc, true))));
        for (KycDocumentType type : KycDocumentType.bookingRequired()) {
            documents.upload(helper, type, applications.own(helper).version(), LocalKycDocumentStorageTest.image());
        }
        if (withPhoto) {
            documents.upload(helper, KycDocumentType.PROFILE_PHOTO, applications.own(helper).version(), LocalKycDocumentStorageTest.image());
        }
        return new Fixture(helperId, helper, admin);
    }

    private static KycDecisionRequest decision(KycApplicationResponse application, Long rejectedId) {
        List<KycDecisionRequest.DocumentDecision> decisions = application.documents().stream()
                .map(document -> new KycDecisionRequest.DocumentDecision(document.documentId(),
                        Objects.equals(document.documentId(), rejectedId) ? KycDocumentStatus.REJECTED : KycDocumentStatus.APPROVED,
                        Objects.equals(document.documentId(), rejectedId) ? "Synthetic portrait correction" : null))
                .toList();
        return new KycDecisionRequest(application.version(), application.submissionNumber(),
                rejectedId == null ? "APPROVED" : "REJECTED",
                rejectedId == null ? null : "Synthetic profile photo correction required", decisions, List.of());
    }

    private static MockMultipartFile previousPhoto() {
        try {
            BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics();
            try {
                graphics.setColor(Color.BLUE);
                graphics.fillRect(0, 0, 16, 16);
            } finally {
                graphics.dispose();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!javax.imageio.ImageIO.write(image, "png", output)) {
                throw new IOException("Synthetic PNG encoder unavailable");
            }
            return new MockMultipartFile("file", "previous-profile.png", "image/png", output.toByteArray());
        } catch (IOException error) {
            throw new AssertionError(error);
        }
    }

    private record Fixture(long helperId, org.springframework.security.core.Authentication helper,
            org.springframework.security.core.Authentication admin) {}
}
