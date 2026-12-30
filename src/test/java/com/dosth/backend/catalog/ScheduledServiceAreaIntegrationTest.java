package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.ServiceAreaPreference;
import com.dosth.backend.service.ScheduledServiceAreaService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class ScheduledServiceAreaIntegrationTest extends CatalogApiTestSupport {
    @Autowired ScheduledServiceAreaService areas;

    @Test void helperServiceAreaApiReadsAndReplacesDeclaredCoverage() throws Exception {
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        String token=AdminTestSupport.generateToken(encoder,issuer,appAudience,helper,"HELPER");
        api.perform(get("/api/v1/helpers/me/service-areas").header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        String validFrom=Instant.now().minusSeconds(60).toString();
        String body="{\"areas\":[{\"latitude\":20,\"longitude\":85,\"radius_meters\":2500,\"valid_from\":\""+validFrom+"\",\"active\":true}]}";
        api.perform(put("/api/v1/helpers/me/service-areas").header("Authorization","Bearer "+token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].radius_meters").value(2500));
        api.perform(get("/api/v1/helpers/me/service-areas").header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].latitude").value(20.0));
    }

    @Test void helperCannotReplaceAreasThatWouldStrandAnAcceptedFutureAssignment() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED"),category=category(true);
        Instant start=Instant.now().plusSeconds(2*60*60);
        long booking=db.queryForObject("INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at) VALUES (?,?,?,'SCHEDULED','ASSIGNED','Service area fixture',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300,now()) RETURNING id",Long.class,customer,helper,category,start.atOffset(ZoneOffset.UTC));
        db.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation) VALUES (?,?,?, ?,0)",booking,helper,start.atOffset(ZoneOffset.UTC),start.plusSeconds(60*60).atOffset(ZoneOffset.UTC));
        db.update("INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,now()-interval '1 day')",helper);
        var auth=helperAuth(helper);
        assertThatThrownBy(()->areas.replace(auth,List.of(new ServiceAreaPreference(0d,0d,250,Instant.now().minusSeconds(60),null,true))))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("SERVICE_AREA_CONFLICT"));
        assertThat(db.queryForObject("SELECT count(*) FROM helper_service_areas WHERE helper_id=?",Integer.class,helper)).isEqualTo(1);
        var saved=areas.replace(auth,List.of(new ServiceAreaPreference(20d,85d,2500,Instant.now().minusSeconds(60),null,true)));
        assertThat(saved).hasSize(1);assertThat(saved.getFirst().radiusMeters()).isEqualTo(2500);
    }

    private JwtAuthenticationToken helperAuth(long helper) {
        var jwt=Jwt.withTokenValue("isolated-test").header("alg","none").subject(Long.toString(helper)).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority("ROLE_HELPER")));
    }
}
