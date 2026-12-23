package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.entity.KycDocument;
import com.dosth.backend.entity.KycDocumentStatus;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.repository.KycApplicationRepository;
import com.dosth.backend.repository.KycDocumentRepository;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
class HelperEligibilityBulkTest {
    @Mock JdbcTemplate jdbc;
    @Mock KycApplicationRepository applications;
    @Mock KycDocumentRepository documents;
    @Mock LocalKycDocumentStorage storage;

    @Test
    void readsKycForAHelperBatchWithoutRowLocks() throws Exception {
        AtomicReference<String> sql = new AtomicReference<>();
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            sql.set(invocation.getArgument(0));
            @SuppressWarnings("unchecked") RowMapper<Object> mapper = invocation.getArgument(1);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong(1)).thenReturn(7L);
            when(row.getString(2)).thenReturn("HELPER");
            when(row.getString(3)).thenReturn("ACTIVE");
            when(row.getString(4)).thenReturn("APPROVED");
            when(row.getString(5)).thenReturn("APPROVED");
            mapper.mapRow(row, 0);
            return List.of();
        });
        when(documents.currentForHelpers(List.of(7L))).thenReturn(currentDocuments());
        when(storage.usable(anyString(), anyLong(), anyString())).thenReturn(true);

        HelperEligibilityService service = new HelperEligibilityService(jdbc, applications, documents, storage);
        var result = service.checkAll(List.of(7L));

        assertThat(result.get(7L).eligible()).isTrue();
        assertThat(sql.get()).doesNotContain("FOR SHARE");
        verify(documents).currentForHelpers(List.of(7L));
    }

    private static List<KycDocument> currentDocuments() {
        List<KycDocument> result = new ArrayList<>();
        int index = 0;
        for (KycDocumentType type : KycDocumentType.values()) {
            result.add(new KycDocument(index + 1L, 7L, type, "helpers/7/" + type.directory() + "/"
                    + "0123456789abcdef0123456789abcdef.jpg", "document.jpg", "image/jpeg", 128,
                    "a".repeat(64), 1, true, KycDocumentStatus.APPROVED, null, null,
                    null, null, null, null));
            index++;
        }
        return List.copyOf(result);
    }
}
