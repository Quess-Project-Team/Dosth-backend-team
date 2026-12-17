package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.DynamicFieldValidation;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;
class DynamicFieldValidationTest {
 private final ObjectMapper json=new ObjectMapper();private final DynamicFieldValidation validator=new DynamicFieldValidation();
 @ParameterizedTest @CsvSource({"TEXT,'\"hello\"'","TEXTAREA,'\"hello\"'","NUMBER,3","BOOLEAN,false","SELECT,'\"a\"'","MULTI_SELECT,'[\"a\"]'"})
 void acceptsAllSixTypes(String type,String value) throws Exception{var fields=json.readTree("[{\"id\":\"answer\",\"type\":\""+type+"\",\"required\":true,\"options\":[{\"value\":\"a\"}]}]");assertThat(validator.validate(fields,json.readTree("{\"answer\":"+value+"}")).has("answer")).isTrue();}
 @Test void requiredUnknownTypesAndDuplicateSelectionsAreRejected() throws Exception{
  var fields=json.readTree("[{\"id\":\"answer\",\"type\":\"MULTI_SELECT\",\"required\":true,\"options\":[{\"value\":\"a\"}]}]");
  for(String values:new String[]{"{}","{\"answer\":null}","{\"answer\":[]}","{\"answer\":[\"a\",\"a\"]}","{\"answer\":[\"b\"]}","{\"answer\":[\"a\"],\"unknown\":1}"}){var v=json.readTree(values);assertThatThrownBy(()->validator.validate(fields,v)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
 }
 @Test void numericBoundsStepsAndFrontendFloatingNoise() throws Exception{
  var fields=json.readTree("[{\"id\":\"n\",\"type\":\"NUMBER\",\"required\":true,\"minimum\":0,\"maximum\":1,\"step\":0.1}]");
  assertThat(validator.validate(fields,json.readTree("{\"n\":0.30000000000000004}")).path("n").decimalValue()).isEqualByComparingTo("0.3");
  for(String value:new String[]{"1.1","-1","0.25","\"0.3\""}){var v=json.readTree("{\"n\":"+value+"}");assertThatThrownBy(()->validator.validate(fields,v)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
 }
 @Test void defaultsOptionalNullAndTextLimits() throws Exception{
  var fields=json.readTree("[{\"id\":\"t\",\"type\":\"TEXT\",\"required\":false,\"maxLength\":3,\"defaultValue\":\"yes\"}]");assertThat(validator.validate(fields,json.readTree("{}")).path("t").asText()).isEqualTo("yes");assertThat(validator.validate(fields,json.readTree("{\"t\":null}")).path("t").isNull()).isTrue();var bad=json.readTree("{\"t\":\"long\"}");assertThatThrownBy(()->validator.validate(fields,bad)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
 }
 @Test void publicationRejectsInvalidDefaultsAndFieldMetadata() throws Exception{
  var config=new com.dosth.backend.dynamic.ServiceConfigurationValidator(validator);
  for(String field:new String[]{"{\"id\":\"x\",\"label\":\"X\",\"type\":\"NUMBER\",\"required\":true,\"step\":0.1,\"defaultValue\":0.25}","{\"id\":\"x\",\"label\":\"X\",\"type\":\"TEXT\",\"required\":false,\"placeholder\":{}}"}){var d=json.readTree("{\"currency\":\"INR\",\"priceMinor\":1,\"fields\":["+field+"]}");assertThatThrownBy(()->config.validate("FIXED",d)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
 }
}
