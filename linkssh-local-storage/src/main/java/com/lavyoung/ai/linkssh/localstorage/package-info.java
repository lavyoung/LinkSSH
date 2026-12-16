/**
 * 本地文件权限与独占目录锁技术支持。
 *
 * <p>供组合根和业务模块基础设施复用，不依赖其他 LinkSSH 模块。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@ApplicationModule(
    displayName = "Local Storage",
    allowedDependencies = {}
)
package com.lavyoung.ai.linkssh.localstorage;

import org.springframework.modulith.ApplicationModule;
