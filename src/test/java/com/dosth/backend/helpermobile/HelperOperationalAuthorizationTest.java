package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.HelperMobileActor;
import com.dosth.backend.service.HelperWorkflowActor;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HelperOperationalAuthorizationTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final HelperMobileActor actors=new HelperMobileActor(jdbc);

    @ParameterizedTest @ValueSource(strings={"PENDING_APPROVAL","REJECTED"})
    void currentDatabaseApprovalRestrictsOperationsButRetainsAccountAccess(String approval){
        state("ACTIVE",approval);
        var token=token("42","HELPER");
        assertThat(actors.requireHelper(token,false)).isEqualTo(42);
        denied(()->actors.requireOperationalHelper(token,false),HttpStatus.FORBIDDEN,"HELPER_NOT_ELIGIBLE");
        denied(()->actors.requireOperationalHelper(token,true),HttpStatus.FORBIDDEN,"HELPER_NOT_ELIGIBLE");
        var workflow=new HelperWorkflowActor(jdbc,actors);
        assertThat(workflow.participant(token,true).id()).isEqualTo(42);
        denied(()->workflow.operationalParticipant(token,true),HttpStatus.FORBIDDEN,"HELPER_NOT_ELIGIBLE");
    }

    @Test void approvedAccessUsesExistingSharedAndExclusiveDatabaseLocks(){
        state("ACTIVE","APPROVED");
        assertThat(actors.requireOperationalHelper(token("42","HELPER"),false)).isEqualTo(42);
        assertThat(actors.requireOperationalHelper(token("42","HELPER"),true)).isEqualTo(42);
        verify(jdbc).query(endsWith(" FOR SHARE OF h,u"),any(RowMapper.class),eq(42L));
        verify(jdbc).query(endsWith(" FOR UPDATE OF h,u"),any(RowMapper.class),eq(42L));
    }

    @ParameterizedTest @CsvSource({"ACTIVE,SUSPENDED,HELPER_ACCOUNT_SUSPENDED", "SUSPENDED,APPROVED,HELPER_ACCOUNT_SUSPENDED", "DEACTIVATED,APPROVED,HELPER_ACCOUNT_DEACTIVATED"})
    void restrictedAccountsCannotUseRecoveryOrOperationalAccess(String account,String approval,String code){
        state(account,approval);
        denied(()->actors.requireHelper(token("42","HELPER"),true),HttpStatus.FORBIDDEN,code);
        denied(()->actors.requireOperationalHelper(token("42","HELPER"),false),HttpStatus.FORBIDDEN,code);
    }

    @Test void missingOrCrossRoleCredentialsFailBeforeDatabaseAccess(){
        denied(()->actors.requireOperationalHelper(null,false),HttpStatus.UNAUTHORIZED,"AUTHENTICATION_FAILED");
        for(String role:List.of("ADMIN","CUSTOMER"))
            denied(()->actors.requireOperationalHelper(token("42",role),false),HttpStatus.FORBIDDEN,"FORBIDDEN");
        var mixed=new JwtAuthenticationToken(token("42","HELPER").getToken(),List.of(new SimpleGrantedAuthority("ROLE_HELPER"),new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        denied(()->actors.requireOperationalHelper(mixed,false),HttpStatus.FORBIDDEN,"FORBIDDEN");
        for(String id:List.of("0","-1","invalid","9223372036854775808"))
            denied(()->actors.requireOperationalHelper(token(id,"HELPER"),false),HttpStatus.FORBIDDEN,"FORBIDDEN");
        verifyNoInteractions(jdbc);
    }

    @Test void staleRoleClaimCannotResurrectMissingCurrentHelperAccount(){
        when(jdbc.query(anyString(),any(RowMapper.class),eq(42L))).thenReturn(List.of());
        denied(()->actors.requireOperationalHelper(token("42","HELPER"),false),HttpStatus.FORBIDDEN,"FORBIDDEN");
    }

    @SuppressWarnings("unchecked")
    private void state(String account,String approval){
        when(jdbc.query(anyString(),any(RowMapper.class),eq(42L))).thenReturn(List.<String[]>of(new String[]{account,approval}));
    }
    private JwtAuthenticationToken token(String id,String role){
        return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic-unit-token").header("alg","HS256").subject(id).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    }
    private void denied(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,HttpStatus status,String code){
        assertThatThrownBy(action).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.getStatus()).isEqualTo(status);assertThat(e.getCode()).isEqualTo(code);});
    }
}
