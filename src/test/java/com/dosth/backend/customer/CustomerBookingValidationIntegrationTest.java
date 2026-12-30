package com.dosth.backend.customer;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.service.CustomerBookingService;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class CustomerBookingValidationIntegrationTest {
    private static final String SCHEMA="booking_validation_"+UUID.randomUUID().toString().replace("-", "");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))throw new IllegalStateException("Dedicated database required");
        r.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA+",public");
        r.add("spring.flyway.schemas",()->SCHEMA);r.add("spring.flyway.default-schema",()->SCHEMA);
        r.add("spring.flyway.init-sqls",()->List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("helper.workflows.enabled",()->false);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerCatalogRepository catalog;
    @Autowired CustomerBookingService bookings;
    long customer,category,task,foreign,inactive;
    @BeforeEach void fixture(){
        customer=AdminTestSupport.createCustomerUser(jdbc,"ACTIVE");category=category();long other=category();
        task=task(category,true);foreign=task(other,true);inactive=task(category,false);
        jdbc.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from,effective_to) VALUES (?,300,1,10,now()-interval '1 day',now()+interval '1 day')",category);
        jdbc.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,900,1,10,now()+interval '1 day')",category);
    }
    long category(){return jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"validation-"+UUID.randomUUID());}
    long task(long category,boolean active){return jdbc.queryForObject("INSERT INTO tasks(category_id,name,active) VALUES (?,?,?) RETURNING id",Long.class,category,"task-"+UUID.randomUUID(),active);}
    CustomerBookingCreateRequest request(List<Long> tasks,OffsetDateTime scheduled){return new CustomerBookingCreateRequest(category,tasks,"Isolated fixture",new BigDecimal("20"),new BigDecimal("85"),scheduled,BigDecimal.ONE,null);}
    @Test void allCustomerRateQueriesExcludeFutureEffectiveRates(){
        assertThat(catalog.getCategoryFormConfig(category).orElseThrow().hourlyRate()).isEqualByComparingTo("300");
        assertThat(catalog.findCategoryById(category).orElseThrow().startingHourlyRate()).isEqualByComparingTo("300");
        assertThat(catalog.listActiveCategories().stream().filter(c->c.id().equals(category)).findFirst().orElseThrow().startingHourlyRate()).isEqualByComparingTo("300");
    }
    @Test void bookingAndQuoteUseCurrentRateAndPreserveScheduledRequestTimePricing(){
        var quote=bookings.estimatePrice(new BookingEstimateRequest(category,List.of(task),new BigDecimal("20"),new BigDecimal("85"),"Isolated fixture",null,BigDecimal.ONE));
        var immediate=bookings.createBooking(customer,request(List.of(task),null));
        var scheduled=bookings.createBooking(customer,request(List.of(task),OffsetDateTime.now().plusDays(2)));
        assertThat(immediate.hourlyRate()).isEqualByComparingTo(quote.hourlyRate());
        assertThat(scheduled.hourlyRate()).isEqualByComparingTo("300");
        assertThat(immediate.estimateAmount()).isEqualByComparingTo(quote.totalEstimate());
    }
    @Test void invalidTasksProduceControlledErrorsWithoutPartialBookings(){
        for(var ids:List.of(List.of(foreign),List.of(inactive),List.of(Long.MAX_VALUE),List.of(task,task),Arrays.asList(task,null),List.of(-1L))){
            assertThatThrownBy(()->bookings.createBooking(customer,request(ids,null))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("INVALID_TASK_SELECTION"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE customer_id=?",Integer.class,customer)).isZero();
    }
    @Test void validSelectionPersistsExactlyTheSelectedTasks(){
        var result=bookings.createBooking(customer,request(List.of(task),null));
        assertThat(jdbc.queryForList("SELECT task_id FROM booking_items WHERE booking_id=?",Long.class,result.id())).containsExactly(task);
    }
    @Test void expiredRateIsNotSelectedAtItsExclusiveEnd(){
        jdbc.update("DELETE FROM category_rates WHERE category_id=?",category);
        jdbc.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from,effective_to) VALUES (?,800,1,10,now()-interval '1 day',now())",category);
        jdbc.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,400,1,10,now())",category);
        assertThat(catalog.getCategoryFormConfig(category).orElseThrow().hourlyRate()).isEqualByComparingTo("400");
    }
}
