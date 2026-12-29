package com.dosth.backend.helpers;

import com.dosth.backend.Controller.AdminHelperController;
import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperDirectoryResponse;
import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.service.HelperDirectoryService;
import com.dosth.backend.service.HelperManagementService;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = AdminHelperController.class)
@AutoConfigureMockMvc(addFilters = false)
class AdminHelperControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private HelperDirectoryService service;

    @MockitoBean
    private HelperManagementService managementService;

    @Test
    void returnsEmptyDataEnvelope() throws Exception {
        when(service.listHelpers()).thenReturn(new HelperDirectoryResponse(List.of()));

        mockMvc.perform(get("/api/v1/admin/helpers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void databaseFailureIsNotReportedAsEmptySuccess() throws Exception {
        when(service.listHelpers()).thenThrow(new DataAccessResourceFailureException("database unavailable"));

        mockMvc.perform(get("/api/v1/admin/helpers"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void helperProfileEditEndpointIsRemoved() throws Exception {
        mockMvc.perform(patch("/api/v1/admin/helpers/42")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Blocked Edit\"}"))
                .andExpect(status().isMethodNotAllowed());

        verify(managementService, never()).updateProfile(any(), any(), any());
    }

    @Test
    void reactivateHelperReturnsUpdatedDirectoryItemAndRejectsInvalidId() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        HelperDirectoryItemResponse response = new HelperDirectoryItemResponse(
                42L, "Test Helper", "+919900000001", null,
                HelperApprovalStatus.APPROVED, BigDecimal.ZERO, 0, BigDecimal.ZERO,
                now, now, now, UserStatus.ACTIVE, 0L, List.of(), null
        );
        when(managementService.reactivateHelper(42L, null)).thenReturn(response);

        mockMvc.perform(patch("/api/v1/admin/helpers/42/reactivate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user_id").value(42))
                .andExpect(jsonPath("$.account_status").value("ACTIVE"))
                .andExpect(jsonPath("$.approval_status").value("APPROVED"));

        mockMvc.perform(patch("/api/v1/admin/helpers/abc/reactivate"))
                .andExpect(status().isBadRequest());
    }
}
