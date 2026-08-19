package com.example.devsim.api.ws;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** WS channels per docs §12.3 (M1 subset: terminal + task-events). */
@Configuration
@EnableWebSocket
@Profile("!cli")
public class WebSocketConfig implements WebSocketConfigurer {

    private final TerminalWebSocketHandler terminalHandler;
    private final TaskEventsWebSocketHandler taskEventsHandler;

    public WebSocketConfig(TerminalWebSocketHandler terminalHandler,
                           TaskEventsWebSocketHandler taskEventsHandler) {
        this.terminalHandler = terminalHandler;
        this.taskEventsHandler = taskEventsHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(terminalHandler, "/ws/terminal/{instanceId}").setAllowedOrigins("*");
        registry.addHandler(taskEventsHandler, "/ws/task-events/{instanceId}").setAllowedOrigins("*");
    }
}
