package com.dosth.backend.maps;

import com.dosth.backend.config.GoogleMapsProperties;
import com.dosth.backend.dto.MapsDtos.Coordinates;
import com.dosth.backend.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.*;
import java.time.*;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GoogleMapsClientTest {
    GoogleMapsClient client;MockRestServiceServer server;
    @BeforeEach void setup(){var builder=RestClient.builder();server=MockRestServiceServer.bindTo(builder).build();var p=new GoogleMapsProperties(true,"synthetic-provider-credential",1000,2000,90,20);client=new GoogleMapsClient(p,builder.build(),new ObjectMapper(),new GoogleMapsQuotaService(p,Clock.systemUTC()));}
    @AfterEach void verify(){server.verify();}
    @Test void invalidKeyMetadataIsSanitized(){
        server.expect(anything()).andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("{\"error\":{\"message\":\"synthetic-provider-credential\",\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}"));
        assertThatThrownBy(()->client.geocode(1,"Synthetic")).isInstanceOfSatisfying(MapsProviderException.class,e->{assertThat(e.reason()).isEqualTo(MapsProviderException.Reason.INVALID_CREDENTIAL);assertThat(e.getMessage()).doesNotContain("synthetic-provider-credential");assertThat(e.getCause()).isNull();});
    }
    @ParameterizedTest @ValueSource(strings={"synthetic-provider-credential","\\u0073ynthetic-provider-credential"}) void successfulResponseCannotEchoCredential(String reflected){
        server.expect(anything()).andRespond(withSuccess("{\"suggestions\":[{\"placePrediction\":{\"placeId\":\"test\",\"text\":{\"text\":\""+reflected+"\"}}}]}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(()->client.autocomplete(1,"Synthetic")).isInstanceOfSatisfying(MapsProviderException.class,e->assertThat(e.reason()).isEqualTo(MapsProviderException.Reason.MALFORMED_RESPONSE));
    }
    @Test void autocompleteUsesFixedHostHeaderAndNarrowMask(){
        server.expect(requestTo("https://places.googleapis.com/v1/places:autocomplete")).andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Goog-Api-Key","synthetic-provider-credential"))
            .andExpect(header("X-Goog-FieldMask","suggestions.placePrediction.placeId,suggestions.placePrediction.text.text"))
            .andRespond(withSuccess("{\"suggestions\":[{\"placePrediction\":{\"placeId\":\"ChIJ_test\",\"text\":{\"text\":\"Synthetic address\"}}}]}",MediaType.APPLICATION_JSON));
        assertThat(client.autocomplete(1,"Synthetic").suggestions()).hasSize(1);
    }
    @Test void detailsNormalizesCoordinatesAndAttributions(){
        server.expect(requestTo("https://places.googleapis.com/v1/places/ChIJ_test")).andRespond(withSuccess("{\"id\":\"ChIJ_test\",\"formattedAddress\":\"Synthetic\",\"location\":{\"latitude\":20,\"longitude\":85},\"attributions\":[{\"provider\":\"Synthetic provider\",\"providerUri\":\"https://example.test\"}]}",MediaType.APPLICATION_JSON));
        assertThat(client.place(1,"ChIJ_test").attributions()).hasSize(1);
    }
    @Test void forwardGeocodingEncodesAddressAsSinglePathSegmentAndReturnsAmbiguity(){
        server.expect(requestTo("https://geocode.googleapis.com/v4/geocode/address/7%2F1%20Synthetic%20%23A"))
            .andRespond(withSuccess("{\"results\":["+place()+","+place()+"]}",MediaType.APPLICATION_JSON));
        var result=client.geocode(1,"7/1 Synthetic #A");assertThat(result.results()).hasSize(2);assertThat(result.ambiguous()).isTrue();
    }
    @Test void reverseUsesV4AndPreservesEmptyResult(){
        server.expect(requestTo("https://geocode.googleapis.com/v4/geocode/location?location.latitude=20.0&location.longitude=85.0"))
            .andRespond(withSuccess("{\"results\":[]}",MediaType.APPLICATION_JSON));
        assertThat(client.reverse(1,new Coordinates(20d,85d)).resultStatus()).isEqualTo("EMPTY_RESULT");
    }
    @Test void routesReturnsOnlyRealRoadMetrics(){
        server.expect(requestTo("https://routes.googleapis.com/directions/v2:computeRoutes")).andExpect(method(HttpMethod.POST))
            .andExpect(content().json("{\"origin\":{\"location\":{\"latLng\":{\"latitude\":20,\"longitude\":85}}},\"destination\":{\"location\":{\"latLng\":{\"latitude\":21,\"longitude\":86}}},\"travelMode\":\"DRIVE\",\"computeAlternativeRoutes\":false}"))
            .andRespond(withSuccess("{\"routes\":[{\"distanceMeters\":2400,\"duration\":\"480.125s\",\"polyline\":{\"encodedPolyline\":\"synthetic\"}}]}",MediaType.APPLICATION_JSON));
        assertThat(client.route(1,new Coordinates(20d,85d),new Coordinates(21d,86d)).durationSeconds()).isEqualTo(480.125);
    }
    @ParameterizedTest @CsvSource({"401,HTTP_401","403,HTTP_403","429,HTTP_429","503,HTTP_5XX","400,UNSUPPORTED_OPERATION","302,PROVIDER_UNAVAILABLE"})
    void errorsNeverRetainCredentialBody(int status,String reason){
        server.expect(anything()).andRespond(withStatus(HttpStatus.valueOf(status)).body("synthetic-provider-credential"));
        assertThatThrownBy(()->client.autocomplete(1,"Synthetic")).isInstanceOf(MapsProviderException.class)
            .hasMessage("Maps provider unavailable: "+reason).hasNoCause();
    }
    @ParameterizedTest @ValueSource(strings={"broken","[]","{\"error\":{\"message\":\"synthetic-provider-credential\"}}","{\"results\":[{\"placeId\":\"test\"}]}","{\"results\":false}"})
    void malformedResponsesFailClosed(String body){server.expect(anything()).andRespond(withSuccess(body,MediaType.APPLICATION_JSON));assertThatThrownBy(()->client.geocode(1,"Synthetic")).isInstanceOf(MapsProviderException.class).hasMessage("Maps provider unavailable: MALFORMED_RESPONSE");}
    @Test void oversizedResponsesAreRejected(){server.expect(anything()).andRespond(withSuccess(" ".repeat(65537),MediaType.APPLICATION_JSON));assertThatThrownBy(()->client.geocode(1,"Synthetic")).hasMessage("Maps provider unavailable: MALFORMED_RESPONSE");}
    @ParameterizedTest @CsvSource({"TLS,TLS_FAILURE","DNS,DNS_FAILURE","TIMEOUT,NETWORK_TIMEOUT"})
    void transportFailuresAreSanitized(String type,String reason){
        IOException failure=switch(type){case "TLS"->new SSLException("synthetic-provider-credential");case "DNS"->new UnknownHostException("synthetic-provider-credential");default->new SocketTimeoutException("synthetic-provider-credential");};
        server.expect(anything()).andRespond(withException(failure));
        assertThatThrownBy(()->client.geocode(1,"Synthetic")).hasMessage("Maps provider unavailable: "+reason).hasNoCause();
    }
    @Test void missingOrDisabledCredentialsMakeNoRequests(){
        for(boolean enabled:new boolean[]{false,true}){var p=new GoogleMapsProperties(enabled,"",1000,2000,90,20);var c=new GoogleMapsClient(p,RestClient.builder().build(),new ObjectMapper(),new GoogleMapsQuotaService(p,Clock.systemUTC()));assertThatThrownBy(()->c.geocode(1,"Synthetic")).hasMessage("Maps provider unavailable: "+(enabled?"MISSING_CREDENTIAL":"FEATURE_DISABLED"));}
    }
    @ParameterizedTest @ValueSource(strings={"https://example.test/key","../test","a?key=b","a%2Fb",""})
    void invalidPlaceIdentifiersNeverReachNetwork(String id){assertThatThrownBy(()->client.place(1,id)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);}
    @Test void emptyRouteIsNotFabricated(){server.expect(anything()).andRespond(withSuccess("{\"routes\":[]}",MediaType.APPLICATION_JSON));assertThatThrownBy(()->client.route(1,new Coordinates(20d,85d),new Coordinates(21d,86d))).hasMessage("Maps provider unavailable: EMPTY_RESULT");}
    private String place(){return "{\"placeId\":\"ChIJ_test\",\"formattedAddress\":\"Synthetic\",\"location\":{\"latitude\":20,\"longitude\":85}}";}
}
