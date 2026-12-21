package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.HelperReviewResponse;
import com.dosth.backend.dto.CustomerMobileDtos.PublicHelperResponse;
import com.dosth.backend.service.CustomerHelperDiscoveryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomerHelperDiscoveryServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private CustomerHelperDiscoveryService discoveryService;

    @Test
    void discoverHelpersReturnsPage() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);

        PublicHelperResponse helper = new PublicHelperResponse(
                201L, "Sunil Kumar",
                "/api/v1/public/helpers/201/profile-picture?v=0123456789abcdef",
                "0123456789abcdef",
                new BigDecimal("4.85"), 24, new BigDecimal("95.50"),
                List.of("Cleaning")
        );

        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(helper));

        CustomerPageResponse<PublicHelperResponse> page = discoveryService.discoverHelpers(1L, 0, 20);

        assertThat(page.totalElements()).isEqualTo(1L);
        assertThat(page.content()).hasSize(1);
        assertThat(page.content().getFirst().fullName()).isEqualTo("Sunil Kumar");
    }

    @Test
    void getHelperProfileRejectsMissingOrUnapproved() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(999L))).thenReturn(List.of());

        assertThatThrownBy(() -> discoveryService.getHelperProfile(999L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void getHelperReviewsReturnsReviewList() {
        HelperReviewResponse review = new HelperReviewResponse(
                1L, 100L, 5, "Excellent service!", null, "Thank you!"
        );
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(201L))).thenReturn(List.of(review));

        List<HelperReviewResponse> reviews = discoveryService.getHelperReviews(201L);

        assertThat(reviews).hasSize(1);
        assertThat(reviews.getFirst().score()).isEqualTo(5);
        assertThat(reviews.getFirst().comment()).isEqualTo("Excellent service!");
    }
}
