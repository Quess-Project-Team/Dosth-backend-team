package com.dosth.backend.service;

import com.dosth.backend.dto.HelperWorkflowDtos.Event;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.*;

@Component
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.realtime.enabled"},havingValue="true")
public class HelperRealtimeHandler extends TextWebSocketHandler {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    private record Client(long helper,JwtAuthenticationToken auth,WebSocketSession socket){}
    private final ConcurrentHashMap<String,Client> clients=new ConcurrentHashMap<>();
    private final HelperMobileActor actors;private final HelperNotificationAudience audience;private final ObjectMapper json;
    public HelperRealtimeHandler(HelperMobileActor actors,HelperNotificationAudience audience,ObjectMapper json){this.actors=actors;this.audience=audience;this.json=json;}
    @Override public void afterConnectionEstablished(WebSocketSession session)throws Exception{
        try{
            if(!(session.getPrincipal() instanceof JwtAuthenticationToken token)||!fresh(token))throw new IllegalArgumentException();
            long helper=actors.requireOperationalHelper(token,false);
            if(clients.values().stream().filter(c->c.helper()==helper).count()>=10){session.close(CloseStatus.POLICY_VIOLATION);return;}
            clients.put(session.getId(),new Client(helper,token,new ConcurrentWebSocketSessionDecorator(session,5000,65536)));
        }catch(RuntimeException e){session.close(CloseStatus.POLICY_VIOLATION);}
    }
    @Override protected void handleTextMessage(WebSocketSession session,TextMessage message)throws Exception{
        // No client-selected destinations, recipients or forged lifecycle events. REST owns commands.
        clients.remove(session.getId());session.close(CloseStatus.POLICY_VIOLATION);
    }
    @Override public void afterConnectionClosed(WebSocketSession session,CloseStatus status){clients.remove(session.getId());}
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void deliver(Event event){
        for(var entry:clients.entrySet()){
            var c=entry.getValue();if(c.helper()!=event.recipientUserId())continue;
            try{
                // Preserve account revalidation, but acquire its locks before the booking lock.
                if(!fresh(c.auth())||actors.requireOperationalHelper(c.auth(),false)!=c.helper()){
                    clients.remove(entry.getKey());c.socket().close(CloseStatus.POLICY_VIOLATION);continue;
                }
                audience.lockDelivery(event.recipientUserId(),event.bookingId());
                if(lifecycle!=null&&lifecycle.enabled()&&!audience.validGeneration(c.helper(),event.bookingId(),event.type(),event.assignmentGeneration()))continue;
                if(!fresh(c.auth())||!audience.allowed(c.helper(),event.bookingId(),event.type())){
                    clients.remove(entry.getKey());c.socket().close(CloseStatus.POLICY_VIOLATION);continue;
                }
                if(audience.obsolete(event.bookingId(),event.type()))continue;
                if(c.socket().isOpen())c.socket().sendMessage(new TextMessage(json.writeValueAsString(event)));
            }catch(Exception e){clients.remove(entry.getKey());try{c.socket().close(CloseStatus.SERVER_ERROR);}catch(Exception ignored){}}
        }
    }
    private boolean fresh(JwtAuthenticationToken auth){return auth.isAuthenticated()&&auth.getToken().getExpiresAt()!=null&&auth.getToken().getExpiresAt().isAfter(Instant.now());}
}
