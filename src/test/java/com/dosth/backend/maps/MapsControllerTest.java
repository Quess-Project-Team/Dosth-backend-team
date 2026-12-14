package com.dosth.backend.maps;

import com.dosth.backend.Controller.MapsController;
import com.dosth.backend.config.*;
import com.dosth.backend.service.*;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.dto.MapsDtos.*;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(MapsController.class)
@Import({SecurityConfig.class,GlobalExceptionHandler.class,MapsRequestSizeFilter.class})
class MapsControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean MapsService maps;
    @MockitoBean JwtDecoder decoder;
    @BeforeEach void tokens(){for(String role:List.of("CUSTOMER","HELPER","ADMIN"))when(decoder.decode(role)).thenReturn(Jwt.withTokenValue(role).header("alg","HS256").subject("12").claim("roles",List.of(role)).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build());}
    @Test void anonymousDenied()throws Exception{mvc.perform(post("/api/v1/maps/geocode").contentType("application/json").content("{\"address\":\"Synthetic\"}")).andExpect(status().isUnauthorized());verifyNoInteractions(maps);}
    @Test void adminDenied()throws Exception{mvc.perform(get("/api/v1/maps/places/test").header("Authorization","Bearer ADMIN")).andExpect(status().isForbidden());verifyNoInteractions(maps);}
    @ParameterizedTest @ValueSource(strings={"CUSTOMER","HELPER"}) void permittedRoles(String role)throws Exception{
        when(maps.autocomplete(any(),eq("Synthetic"))).thenReturn(new Predictions("GOOGLE",List.of(),"EMPTY_RESULT"));
        mvc.perform(post("/api/v1/maps/places/autocomplete").header("Authorization","Bearer "+role).contentType("application/json").content("{\"input\":\"Synthetic\"}")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("resultStatus").value("EMPTY_RESULT"));
    }
    @ParameterizedTest @ValueSource(strings={"{}","{\"input\":\"ab\"}","{\"input\":\"\"}"}) void invalidInput(String body)throws Exception{
        mvc.perform(post("/api/v1/maps/places/autocomplete").header("Authorization","Bearer CUSTOMER").contentType("application/json").content(body)).andExpect(status().isBadRequest());verifyNoInteractions(maps);
    }
    @Test void rejectsOversizeWithoutProvider()throws Exception{mvc.perform(post("/api/v1/maps/geocode").header("Authorization","Bearer CUSTOMER").contentType("application/json").content("x".repeat(2049))).andExpect(status().isPayloadTooLarge());verifyNoInteractions(maps);}
    @Test void rejectsOutOfRange()throws Exception{mvc.perform(post("/api/v1/maps/reverse-geocode").header("Authorization","Bearer HELPER").contentType("application/json").content("{\"latitude\":91,\"longitude\":20}")).andExpect(status().isBadRequest());verifyNoInteractions(maps);}
    @Test void sanitizedUnavailable()throws Exception{when(maps.place(any(),eq("test"))).thenThrow(new MapsProviderException(MapsProviderException.Reason.MISSING_CREDENTIAL));mvc.perform(get("/api/v1/maps/places/test").header("Authorization","Bearer CUSTOMER")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("code").value("MAPS_MISSING_CREDENTIAL"));}
}
