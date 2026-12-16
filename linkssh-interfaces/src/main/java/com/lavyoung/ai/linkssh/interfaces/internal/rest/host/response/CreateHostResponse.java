package com.lavyoung.ai.linkssh.interfaces.internal.rest.host.response;

import java.util.UUID;

/**
 * 表示主机配置创建成功的 HTTP 响应。
 *
 * @param hostId 新创建主机的稳定标识
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record CreateHostResponse(UUID hostId) {
}
