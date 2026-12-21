# ADR-0012：通过枚举与公开响应门面统一本地化 HTTP 问题

- 状态：Accepted
- 日期：2026-12-14
- 决策者：LinkSSH Maintainers
- 关系：细化 ADR-0002、ADR-0011；本决策已批准，公开响应门面替代此前过滤器独立固定 JSON 方案

## 背景

用户要求参考同级 Market Forge，采用枚举和统一 I18n，消除 Controller 模板及
超时散落。当前过滤器属于 Bootstrap，不能访问 Interfaces internal；只为 MVC
创建静态工厂不足以统一全部错误输出。Market Forge 提供错误码契约参考，但本次
查看的实现尚未接通后端 MessageSource 解析，不能作为完整国际化实现直接迁移。

## 决策

采用[详细设计](../design/http-i18n-and-ssh-config.md)：Interfaces 根包公开最小
问题定义、响应门面和本地入口错误枚举，内部封装 I18n、JSON 输出及各业务枚举。
保留 HttpProblemSpec 为解析后的快照，保留 ProblemDetail、HTTP 语义及字符串 code。
Controller/Advice/过滤器通过构造器注入同一门面，语言基于 MessageSource 和
请求协商，SSH 超时由同模块强类型配置管理。

不改变纵向业务模块，不向 shared-kernel 搬 HTTP，不引入全局业务错误枚举、
动态配置平台或代码生成。用户已同意并授权助手执行本轮公共支撑改造；实际实现
与验证状态记录于 PROJECT_PLAN.md，不自动批准 ADR-0007 的日志/审计全项目改造。

## 代价与验证

公开协议面增加三个真实供 Bootstrap 使用的类型；静态工厂和现有调用点需一次
迁移，避免两套实现。测试覆盖资源、并发语言、MVC 与前置过滤器两条链路、
码值唯一、错误安全及配置绑定，并运行模块边界验证。具体范围和顺序见详细设计。
