package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * 装配终端控制消息编解码组件，共用应用提供的 JSON 基础配置。
 *
 * <p>仅注册无请求状态的协议组件，不开放 WebSocket 路由，
 * 不创建 SSH 连接、流任务或调度器。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Configuration(proxyBeanMethods = false)
class SshTerminalProtocolConfiguration {

    /**
     * 装配客户端控制消息解码器。
     *
     * @param json Spring Boot 提供或部署方明确替换的共享 JSON Mapper
     * @return 可复用的客户端控制消息解码器
     */
    @Bean
    SshTerminalClientControlCodec sshTerminalClientControlCodec(JsonMapper json) {
        return new SshTerminalClientControlCodec(json);
    }

    /**
     * 装配服务端控制消息编码器。
     *
     * @param json 与客户端解码器共用的 JSON Mapper
     * @return 可复用的服务端控制消息编码器
     */
    @Bean
    SshTerminalServerControlCodec sshTerminalServerControlCodec(JsonMapper json) {
        return new SshTerminalServerControlCodec(json);
    }
}
