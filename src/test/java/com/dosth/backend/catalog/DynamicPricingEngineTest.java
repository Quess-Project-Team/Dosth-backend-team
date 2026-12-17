package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.fasterxml.jackson.databind.*;
import org.springframework.mock.env.MockEnvironment;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class DynamicPricingEngineTest {
 private final ObjectMapper json=new ObjectMapper();private final DynamicFieldValidation fields=new DynamicFieldValidation();private final MockEnvironment env=new MockEnvironment();
 private final CustomerCatalogRepository catalog=mock(CustomerCatalogRepository.class);
 private DynamicPricingEngine engine(){return new DynamicPricingEngine(new ServiceConfigurationValidator(fields),fields,catalog,new PaymentProperties(),env,json);}
 private void approved(){env.setProperty("dynamic.booking.pricing-approved","true");env.setProperty("dynamic.booking.non-hourly-financial-approved","true");env.setProperty("dynamic.booking.non-hourly-fee-percent","2");env.setProperty("dynamic.booking.non-hourly-gst-percent-on-fee","18");}
 @Test void unapprovedPoliciesFailClosed() throws Exception {var d=json.readTree("{}");assertThatThrownBy(()->engine().price(1,"FIXED",d,d)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
 @Test void fixedAuthoritativeMinorUnitsAndExistingFeeOrder() throws Exception {approved();var d=json.readTree("{\"currency\":\"INR\",\"fields\":[],\"priceMinor\":10000}");var result=engine().price(1,"FIXED",d,json.readTree("{\"fieldValues\":{},\"priceMinor\":1}"));assertThat(result.subtotalMinor()).isEqualTo(10000);assertThat(result.feeMinor()).isEqualTo(200);assertThat(result.taxMinor()).isEqualTo(36);assertThat(result.totalMinor()).isEqualTo(10236);}
 @Test void quantityUsesValidatedSteps() throws Exception {approved();var d=json.readTree("{\"currency\":\"INR\",\"fields\":[],\"unitPriceMinor\":1000,\"quantity\":{\"minimum\":1,\"maximum\":5,\"step\":1,\"defaultValue\":1,\"unitLabel\":\"items\"}}");assertThat(engine().price(1,"QUANTITY",d,json.readTree("{\"fieldValues\":{},\"quantity\":3}")).subtotalMinor()).isEqualTo(3000);var bad=json.readTree("{\"fieldValues\":{},\"quantity\":1.5}");assertThatThrownBy(()->engine().price(1,"QUANTITY",d,bad)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
 @Test void packagesMustBeActive() throws Exception {approved();var d=json.readTree("{\"currency\":\"INR\",\"fields\":[],\"packages\":[{\"id\":\"p\",\"name\":\"Test\",\"active\":false,\"priceMinor\":100}]}");var draft=json.readTree("{\"fieldValues\":{},\"packageId\":\"p\"}");assertThatThrownBy(()->engine().price(1,"PACKAGE",d,draft)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);((com.fasterxml.jackson.databind.node.ObjectNode)d.path("packages").get(0)).put("active",true);assertThat(engine().price(1,"PACKAGE",d,draft).subtotalMinor()).isEqualTo(100);}
 @Test void hourlyUsesCurrentCategoryRateAndLegacyRounding() throws Exception {
  approved();when(catalog.getCategoryFormConfig(1L)).thenReturn(java.util.Optional.of(new com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse(1L,"Test",new java.math.BigDecimal("299.99"),java.math.BigDecimal.ONE,java.math.BigDecimal.TEN,true,true)));
  var d=json.readTree("{\"currency\":\"INR\",\"fields\":[],\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}");var result=engine().price(1,"HOURLY",d,json.readTree("{\"fieldValues\":{},\"durationHours\":2.5}"));assertThat(result.subtotalMinor()).isEqualTo(74998);assertThat(result.totalMinor()).isEqualTo(76768);
 }
 @Test void totalsCannotExceedJavascriptSafeMinorUnits() throws Exception {approved();var d=json.readTree("{\"currency\":\"INR\",\"fields\":[],\"priceMinor\":9007199254740991}");var draft=json.readTree("{\"fieldValues\":{}}");assertThatThrownBy(()->engine().price(1,"FIXED",d,draft)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
}
