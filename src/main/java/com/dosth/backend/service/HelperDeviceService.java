package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import java.time.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperDeviceService {
    private final JdbcTemplate jdbc;private final HelperWorkflowActor actors;private final Clock clock;
    public HelperDeviceService(JdbcTemplate jdbc,HelperWorkflowActor actors,@Qualifier("helperMobileClock") Clock clock){this.jdbc=jdbc;this.actors=actors;this.clock=clock;}
    @Transactional public DeviceResult save(Authentication auth,String installation,Device request){
        var actor=actors.participant(auth,true);
        if(installation==null||!installation.matches("[A-Za-z0-9_-]{16,100}")||request.active()==null
                ||!java.util.Set.of("ANDROID","IOS").contains(request.platform())
                ||request.active()&&(request.token()==null||request.token().isBlank()||request.token().length()>2048||request.token().chars().anyMatch(Character::isISOControl)))
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_DEVICE","Use a valid installation, platform and active token");
        try{
            int changed=jdbc.update("""
                INSERT INTO helper_notification_devices(installation_id,user_id,platform,provider_token,active,updated_at) VALUES (?,?,?,?,?,?)
                ON CONFLICT(installation_id) DO UPDATE SET platform=excluded.platform,provider_token=excluded.provider_token,
                    active=excluded.active,updated_at=excluded.updated_at WHERE helper_notification_devices.user_id=excluded.user_id
                """,installation,actor.id(),request.platform(),request.active()?request.token():null,request.active(),at(clock.instant()));
            if(changed!=1)throw conflict();
        }catch(DataIntegrityViolationException e){throw conflict();}
        return new DeviceResult(installation,request.platform(),request.active());
    }
    private ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"DEVICE_UNAVAILABLE","Installation or token is unavailable for this account");}
}
