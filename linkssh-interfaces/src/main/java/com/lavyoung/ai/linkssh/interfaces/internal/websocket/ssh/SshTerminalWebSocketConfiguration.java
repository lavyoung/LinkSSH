package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import java.util.List;

/**
 * 注册终端数据路由；Origin 复用本地 API 的明确白名单。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
@Profile("desktop-local")
@EnableWebSocket
class SshTerminalWebSocketConfiguration implements WebSocketConfigurer {
    private final SshTerminalWebSocketHandler handler;
    private final SshTerminalHandshakeInterceptor handshake;
    private final List<String> origins;

    SshTerminalWebSocketConfiguration(SshTerminalWebSocketHandler handler,
                                      SshTerminalHandshakeInterceptor handshake, @Value("${linkssh.local-api.allowed-origins}") List<String> origins) {
        if (origins.isEmpty() || origins.stream().anyMatch(value -> value.isBlank() || value.contains("*") || value.equals("null"))) {
            throw new IllegalArgumentException("Explicit terminal origins are required");
        }
        this.handler = handler;
        this.handshake = handshake;
        this.origins = List.copyOf(origins);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, SshTerminalHandshakeInterceptor.PATH).addInterceptors(handshake)
            .setAllowedOrigins(origins.toArray(String[]::new));
    }

    @Bean
    ServletServerContainerFactoryBean terminalWebSocketContainer() {
        ServletServerContainerFactoryBean factory = new ServletServerContainerFactoryBean();
        factory.setMaxTextMessageBufferSize(SshTerminalControlProtocol.MAX_MESSAGE_BYTES);
        factory.setMaxBinaryMessageBufferSize(SshTerminalBinaryCodec.MAX_MESSAGE_BYTES);
        return factory;
    }
}
