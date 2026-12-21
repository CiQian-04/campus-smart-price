package edu.fit.trade.trade;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.fit.trade.common.ApiException;
import edu.fit.trade.user.Sessions;
import jakarta.servlet.ServletContext;
import jakarta.websocket.*;
import jakarta.websocket.server.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ChatSocket {
    private final ObjectProvider<ConversationController> conversations;
    private final Sessions sessions;
    private final ObjectMapper mapper;
    private final ServletContext context;
    private final Map<Session,Long> clients=new ConcurrentHashMap<>();

    public ChatSocket(ObjectProvider<ConversationController> conversations,Sessions sessions,ObjectMapper mapper,ServletContext context){
        this.conversations=conversations;this.sessions=sessions;this.mapper=mapper;this.context=context;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void register() throws DeploymentException {
        var container=(ServerContainer)context.getAttribute(ServerContainer.class.getName());
        if(container==null) return;
        container.addEndpoint(ServerEndpointConfig.Builder.create(Channel.class,"/ws/chat")
            .configurator(new ServerEndpointConfig.Configurator(){
                @Override public <T> T getEndpointInstance(Class<T> type){return type.cast(new Channel());}
            }).build());
    }

    public class Channel extends Endpoint {
        private String auth;
        @Override public void onOpen(Session s,EndpointConfig config) {
            s.setMaxIdleTimeout(15000);
            s.setMaxTextMessageBufferSize(8192);
            s.addMessageHandler(String.class,text->{
                try {
                    var msg=mapper.readTree(text);
                    if(auth==null) {
                        String header="Bearer "+msg.path("token").asText();
                        long user=sessions.require(header).id();
                        auth=header;
                        clients.put(s,user);
                        s.setMaxIdleTimeout(180000);
                        s.getAsyncRemote().sendText("ready");
                        return;
                    }
                    String key=msg.path("key").asText();
                    if(!key.matches("[a-zA-Z0-9-]{1,64}")) throw new IllegalArgumentException();
                    try {
                        conversations.getObject().send(auth,msg.path("id").asLong(),new ConversationController.Message(msg.path("content").asText("")));
                        s.getAsyncRemote().sendText(mapper.writeValueAsString(Map.of("key",key,"ok",true)));
                    } catch(ApiException ex){
                        s.getAsyncRemote().sendText(mapper.writeValueAsString(Map.of("key",key,"error",ex.getMessage())));
                    }
                } catch(Exception ex){close(s);}
            });
        }
        @Override public void onClose(Session s,CloseReason reason){clients.remove(s);}
        @Override public void onError(Session s,Throwable error){close(s);}
        private void close(Session s){
            clients.remove(s);
            try{s.close();}catch(Exception ignored){}
        }
    }
    public void notifyAfterCommit(long recipient,long sender) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){
                clients.forEach((s,user)->{
                    if(user==recipient||user==sender) {
                        try {s.getAsyncRemote().sendText("refresh");}
                        catch(IllegalStateException ex){clients.remove(s);}
                    }
                });
            }
        });
    }
}
