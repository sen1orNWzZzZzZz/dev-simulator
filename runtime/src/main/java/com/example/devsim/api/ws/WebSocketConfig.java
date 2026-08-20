package com.example.devsim.api.ws;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** WS channels per docs §12.3 (terminal + task-events), guarded by token handshake auth. */
@Configuration
@EnableWebSocket
@Profile("!cli")
public class WebSocketConfig implements WebSocketConfigurer {

    private final TerminalWebSocketHandler terminalHandler;
    private final TaskEventsWebSocketHandler taskEventsHandler;
    private final AuthHandshakeInterceptor authInterceptor;
    private final String[] allowedOrigins;

    public WebSocketConfig(TerminalWebSocketHandler terminalHandler,
                           TaskEventsWebSocketHandler taskEventsHandler,
                           AuthHandshakeInterceptor authInterceptor,
                           @Value("${devsim.allowed-origins:http://localhost:5173}") String[] allowedOrigins) {
        this.terminalHandler = terminalHandler;
        this.taskEventsHandler = taskEventsHandler;
        this.authInterceptor = authInterceptor;
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(terminalHandler, "/ws/terminal/{instanceId}")
                .addInterceptors(authInterceptor).setAllowedOrigins(allowedOrigins);
        registry.addHandler(taskEventsHandler, "/ws/task-events/{instanceId}")
                .addInterceptors(authInterceptor).setAllowedOrigins(allowedOrigins);
    }
}
