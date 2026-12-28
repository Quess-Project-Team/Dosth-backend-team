package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.Controller.AdminProfilePictureController;
import com.dosth.backend.Controller.CustomerProfilePictureController;
import com.dosth.backend.Controller.HelperAuthController;
import com.dosth.backend.Controller.HelperKycController;
import com.dosth.backend.Controller.HelperMobileController;
import com.dosth.backend.Controller.HelperProfilePictureController;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.Profile;
import com.dosth.backend.dto.HelperRegisterRequest;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.repository.HelperCategoryRepository;
import com.dosth.backend.repository.HelperMobileRepository;
import com.dosth.backend.service.AdminAuditLogService;
import com.dosth.backend.service.EarningsService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobileActor;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperMobileService;
import com.dosth.backend.service.ProfilePictureService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class HelperProfileRestrictionsTest {

    @Test
    void helperCannotUpdateFullNameAndCanReadAndUpdateNickname() throws Exception {
        HelperMobileActor actors = mock(HelperMobileActor.class);
        HelperMobileRepository repository = mock(HelperMobileRepository.class);
        HelperMobileService service = new HelperMobileService(
                actors,
                repository,
                mock(HelperCategoryRepository.class),
                mock(AdminAuditLogService.class),
                mock(HelperEligibilityService.class),
                mock(HelperMobilePresenceStore.class),
                new HelperMobileProperties(Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(30), "dosth:helper-mobile:"),
                Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC),
                mock(EarningsService.class),
                "UTC"
        );
        Authentication auth = new TestingAuthenticationToken("helper-1", null, "ROLE_HELPER");
        when(actors.requireHelper(auth, false)).thenReturn(11L);
        when(actors.requireHelper(auth, true)).thenReturn(11L);
        Profile initial = new Profile(11L, "Registered Legal Name", null, "+919876543210", null,
                "APPROVED", "APPROVED", BigDecimal.ZERO, 0, BigDecimal.ZERO, List.of(),
                OffsetDateTime.now(ZoneOffset.UTC), OffsetDateTime.now(ZoneOffset.UTC), "ACTIVE", false, null);
        Profile updated = new Profile(11L, "Registered Legal Name", "Shiva", "+919876543210", null,
                "APPROVED", "APPROVED", BigDecimal.ZERO, 0, BigDecimal.ZERO, List.of(),
                OffsetDateTime.now(ZoneOffset.UTC), OffsetDateTime.now(ZoneOffset.UTC), "ACTIVE", false, null);
        Profile updatedMultiWord = new Profile(11L, "Registered Legal Name", "Shiva Chowdary", "+919876543210", null,
                "APPROVED", "APPROVED", BigDecimal.ZERO, 0, BigDecimal.ZERO, List.of(),
                OffsetDateTime.now(ZoneOffset.UTC), OffsetDateTime.now(ZoneOffset.UTC), "ACTIVE", false, null);
        when(repository.profile(11L)).thenReturn(initial, updated, updatedMultiWord);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HelperMobileController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/api/v1/helpers/me/profile").principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.full_name").value("Registered Legal Name"));

        mvc.perform(patch("/api/v1/helpers/me/profile").principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Edited Legal Name\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(patch("/api/v1/helpers/me/profile").principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"Shiva\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.full_name").value("Registered Legal Name"))
                .andExpect(jsonPath("$.nickname").value("Shiva"));

        verify(repository).updateNickname(11L, "Shiva");

        mvc.perform(patch("/api/v1/helpers/me/profile").principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"  Shiva Chowdary  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.full_name").value("Registered Legal Name"))
                .andExpect(jsonPath("$.nickname").value("Shiva Chowdary"));

        verify(repository).updateNickname(11L, "Shiva Chowdary");
    }

    @Test
    void helperProfilePictureUploadAndDeleteAreDisabledWhileReadIsPreserved() throws Exception {
        ProfilePictureService pictureService = mock(ProfilePictureService.class);
        Authentication auth = new TestingAuthenticationToken("helper-1", null, "ROLE_HELPER");
        byte[] pngBytes = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        when(pictureService.readHelper(auth)).thenReturn(
                new ProfilePictureService.Delivery(pngBytes, "image/png", "\"v1\"")
        );

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HelperProfilePictureController(pictureService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/api/v1/helpers/me/profile-picture").principal(auth))
                .andExpect(status().isOk());
        mvc.perform(head("/api/v1/helpers/me/profile-picture").principal(auth))
                .andExpect(status().isOk());

        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", pngBytes);
        mvc.perform(multipart(HttpMethod.PUT, "/api/v1/helpers/me/profile-picture").file(file).principal(auth))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/v1/helpers/me/profile-picture").principal(auth))
                .andExpect(status().isMethodNotAllowed());

        verify(pictureService, never()).uploadHelper(any(), any());
        verify(pictureService, never()).removeHelper(any());
    }

    @Test
    void adminAndCustomerProfilePictureControllersRemainUnaffected() throws Exception {
        assertThat(AdminProfilePictureController.class.getDeclaredMethod("upload",
                org.springframework.security.oauth2.jwt.Jwt.class, org.springframework.web.multipart.MultipartFile.class)).isNotNull();
        assertThat(AdminProfilePictureController.class.getDeclaredMethod("remove",
                org.springframework.security.oauth2.jwt.Jwt.class)).isNotNull();
        assertThat(CustomerProfilePictureController.class.getDeclaredMethod("upload",
                org.springframework.security.oauth2.jwt.Jwt.class, org.springframework.web.multipart.MultipartFile.class)).isNotNull();
        assertThat(CustomerProfilePictureController.class.getDeclaredMethod("remove",
                org.springframework.security.oauth2.jwt.Jwt.class)).isNotNull();
        assertThat(HelperAuthController.class.getDeclaredMethod("register",
                HelperRegisterRequest.class)).isNotNull();
        assertThat(HelperKycController.class.getDeclaredMethod("upload",
                Authentication.class, KycDocumentType.class, long.class, org.springframework.web.multipart.MultipartFile.class)).isNotNull();
    }
}
