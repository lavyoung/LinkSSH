# 枚举驱动的 HTTP 问题响应、国际化与 SSH 配置设计

状态：已批准并实现。对应 ADR-0012，验证结果与后续教程范围见 PROJECT_PLAN.md。

## 1. 目标与范围

参考同级 Market Forge 的错误契约、枚举、统一工厂、异常适配及配置绑定方式。
LinkSSH 继续使用 Java 21、Spring Boot 4.1.x、纵向限界上下文、Modulith/ArchUnit、
Tauri 双制品与 SQLite。保持正常成功响应及 HTTP 状态，失败使用 ProblemDetail
和现有 DOMAIN.CODE 字符串码，不增加全局 Response<T> 包装或横向 types 模块。

本轮覆盖已有 HTTP 适配的统一响应、枚举、语言资源和 SSH 等待策略；不扩展到
完整日志平台、审计、重试、工作流、消息中间件或微服务迁移。

## 2. 模块与类型归属

| 位置                               | 类型                                       | 职责                                                                   |
|------------------------------------|--------------------------------------------|------------------------------------------------------------------------|
| interfaces 根包                    | HttpProblemDefinition                      | 公开协议描述契约：status()/code()；titleKey()/detailKey() 按 code 派生 |
| interfaces 根包                    | HttpProblems                               | 公开响应门面，供 Controller、Advice 和 Bootstrap 过滤器使用            |
| interfaces 根包                    | LocalApiHttpProblems 枚举                  | 仅暴露过滤器真实需要的 UNAUTHORIZED、REQUEST_REJECTED 两个定义         |
| internal.rest.support              | DefaultHttpProblems                        | 唯一响应实现，创建正文、响应头及过滤器 JSON 输出                       |
| internal.rest.support              | I18n                                       | 基于 MessageSource 解析文案、规范化语言及安全兜底                      |
| internal.rest.support              | HttpProblemSpec                            | 保留现有 record，表达一次请求翻译完成后的不可变快照                    |
| internal.rest.support              | ProblemHttpConfiguration                   | 配置语言解析及相关 Bean，不额外启用 EnableWebMvc                       |
| internal.rest.host                 | HostHttpProblems 枚举                      | Host 协议问题，例如唯一的 HOST.NOT_FOUND                               |
| internal.rest.ssh                  | SshHttpProblems 枚举                       | SSH 身份、配置及已实现连接用例的问题定义                               |
| internal.rest.ssh                  | SshTimeoutProperties / SshWebConfiguration | 超时绑定、校验及注册                                                   |
| interfaces/src/main/resources/i18n | problems*.properties                       | UTF-8 语言资源                                                         |
| bootstrap                          | 既有本地过滤器及注册配置                   | 继续负责来源、CORS、认证和 no-store；注入公开门面输出拒绝              |

公开三个类型是因为 Bootstrap 有真实调用需求。它们属于 HTTP 技术 API，不进入
业务模块、Domain 或 shared-kernel。Bootstrap 不导入 interfaces.internal，
Interfaces 不反向依赖 Bootstrap。各业务模块公开 API 保持原有职责。

现有 internal.rest.support.HttpProblems 静态工具在本轮迁移后由公开门面及内部
DefaultHttpProblems 替代；一次迁完实际调用点，不长期保留两套同名工厂或取 Bean
的静态工具。公开门面通过构造器注入，禁止静态 ApplicationContext Service Locator。

## 3. 错误契约与枚举

HttpProblemDefinition 只暴露 HttpStatus status ()、String code ()，并提供稳定的
titleKey ()/detailKey () 约定：problems.<code>.title / problems.<code>.detail。
它是协议契约，允许不同功能枚举实现，不能把 HTTP 状态带入业务领域。

枚举构造参数只有状态和显式的稳定 code。例如主机不存在为
NOT_FOUND (HttpStatus.NOT_FOUND, "HOST.NOT_FOUND")。不得按 name ()/ordinal ()
生成对外码，不把中英文句子、Locale、请求参数或 ProblemDetail 放入枚举。

同一码只有一份定义：HOST.NOT_FOUND 归 HostHttpProblems，SSH 入口复用该项，
不在 SSH 枚举再定义一份。LOCAL_API.UNAUTHORIZED/REQUEST_REJECTED 由公开本地
入口枚举定义，过滤器和 MVC Advice 共用。SSH 其余六类中的主机项按上述规则
收拢，其余保留已有 code/状态语义。现有连接失败新增 code 时显式登记和测试，
保留 failure、sessionId、credentialRequired 等已使用的安全扩展字段。

业务结果到枚举的映射保留显式 switch。预期拒绝保持结果类型，不为统一入口把
所有结果改为异常，也不增加基于枚举名字的反射映射。枚举及资源仅登记实际调用
的定义，不先维护一份全部未来业务错误清单。

## 4. 统一响应门面

公开门面提供四项真实需要的能力：

- response (definition)：普通拒绝直接生成 ResponseEntity<ProblemDetail>。
- create (definition)：创建独立正文，供用例添加明确的安全扩展字段。
- responseBuilder (problem)：为扩展正文补充受控响应头并完成响应。
- write (definition, request, response)：供 MVC 之前的过滤器写相同格式的 JSON。

内部流程统一为“定义 → 请求语言 → MessageSource → HttpProblemSpec → 新的
ProblemDetail”。状态、code 不随语言变化；每次调用创建新正文，禁止缓存翻译
后的响应。Controller 只选择定义或补安全字段，不再有 xxxFailure () 模板方法。

write 与 response 使用相同的正文构造逻辑。write 复用配置过 ProblemDetail
支持的 Spring JSON 转换器/序列化设施，不手拼 JSON，不另配一套序列化规则。
响应已提交时不再次写正文；I/O 失败保留原因传播，不能自动重放业务操作。
过滤器此前的来源/认证顺序、CORS 和 no-store 不变。WWW-Authenticate 仍由
认证适配器按真实认证方式设置，通用工厂不对所有 401 强制指定 Bearer。

API 输出 application/problem+json，附 Content-Language；涉及语言协商时合并
Vary: Accept-Language，不覆盖既有 CORS Vary 值，不弱化缓存策略。

## 5. 国际化规则

使用已有 Spring MessageSource，不新增第三方 I18n 框架。I18n 是项目内唯一文案
解析入口，承载支持语言、兜底策略，不成为静态全局工具箱。

- 支持 zh-CN 和 en-US，默认 zh-CN；语言族 en/zh 分别规范化到这两种语言。
- 使用 Spring 的 Accept-Language 解析与权重选择，不手写 HTTP 语言头解析器。
- 禁用系统 Locale 回退，避免在不同机器上产生不同默认语言。
- MVC 方法走请求 Locale；过滤器由同一 LocaleResolver 显式解析 request，
  不能假定 DispatcherServlet 之前 LocaleContextHolder 已准备好。
- 不在单例字段保存当前语言，不依赖异步线程自动继承请求语言。

资源为 i18n/problems_zh_CN.properties、problems_en_US.properties，另提供基础
problems.properties 的安全通用兜底，并统一 UTF-8。每条已注册 code 必须具有
两种语言的 title/detail。缺键测试阻止交付，运行时异常缺键返回对应的通用文案，
禁止把资源键、底层异常或用户输入当作默认错误说明。

本期问题文案使用固定资源，不提供任意 Object... 插值或异常 message 透传接口。
有真实展示需求的变量以后按白名单、类型及长度约束接入，秘密始终不能作为参数。

React 继续 ADR-0002 的 i18next，当前语言由请求层统一发送 Accept-Language。
稳定 code 继续用于界面行为及已存在的界面翻译，未知 code 使用前端通用兜底。
服务端 title/detail 为本地化的 API 说明，前端不翻译原句、不用文案判断业务。
前端页面资源和后端问题资源分别负责各自渠道；本轮不引入跨端资源生成流程。

## 6. 异常与日志边界

LocalApiAuthenticationAdvice 只处理专用身份拒绝，并通过同一公开门面及本地枚举
响应。请求格式/字段校验单独处理，只公开允许的字段名和规则码，不回显 rejectedValue。

不能将所有 IllegalArgumentException/NPE 映射 400，不能把认证 SSH 失败映射为
LinkSSH 会话 401。未预期探测故障、探测超时和网络失败的映射必须与安全诊断一起
交付：即将丢弃 cause/suppressed 时先记录有界脱敏诊断并关联 errorId，不能仅靠
全局 catch-all 隐藏错误而失去排查依据。取消和中断恢复标记，不自动重试写入。
这不是对 Proposed ADR-0007 整体迁移的自动批准。

当前 SshHostKeyProblemAdvice 仅处理公开 ProbeException，使用 DiagnosticRecorder
显式记录一次，再生成含 errorId 的问题响应；不捕获所有 RuntimeException。
诊断不读取异常 message，不把原始 Throwable 交给 Logger；每节点最多 20 帧，
异常关系最多 3 层，每节点最多 2 条 suppressed，总计不超过 8 KiB UTF-8。
已知超时/不可达记 WARN，未预期故障记 ERROR。其余未知异常保留原链继续传播。

## 7. SSH 超时配置

属性前缀为 linkssh.ssh.timeouts，字段为 Duration probe/connect/authentication/close，
默认分别 10s/10s/10s/5s。默认值只定义在强类型配置中；Bootstrap 配置可覆盖，
不在多个 YAML、Controller 或工具类重复声明默认值。配置绑定和注册位于 Interfaces
内部，Controller 注入属性；不依赖 Bootstrap 的配置类型。

启动校验全部非空且为正数；probe 还须满足公开用例当前最长 30 秒的限制。
该上限由 Execution 的公开契约维护并供适配器/配置验证复用，不能在多个位置
各写一个同值上限，也不能通过部署配置放大安全边界。其余预算遵循对应公开用例
的现有约束，新增安全上限应先明确契约，不偷偷改变领域行为。

配置在当前运行期固定，不引入动态刷新或设置页面。进程启动、进程关闭、会话
有效期和凭据存储超时保持各自职责，不因数值相同就并入一个全局 TIMEOUT。

## 8. 依赖与迁移范围

不新增 Maven 模块、不复制 Market Forge 的 types/api 横向模块、不引入 Redis、
MQ 或 JPMS 重构。实际使用的 Spring Boot 配置绑定、Servlet 和日志 API 在
Interfaces POM 声明，由根父 POM 统一版本；已有 Spring Web/Context 能力优先复用。
新公开技术契约及跨模块引用先接受 Modulith/ArchUnit 验证。

迁移顺序：

1. 建立公开问题定义契约和按功能枚举，保留 code/status，校验重复定义。
2. 接入 I18n、语言资源及统一实现，完成并发、缺键、兜底和序列化测试。
3. 迁移 Controller/Advice，删除重复模板及旧静态工厂；同步测试及协议字段。
4. 过滤器注入公开门面，移除手拼 JSON；验证来源/CORS/401/403/语言及秘密不回显。
5. 绑定 SSH 超时配置，移除四处 Controller 固定预算并验证启动校验。
6. 完成公钥探测的安全故障映射、实际协议回归，回到任务 B 的密码入口及真实登录。

这些是 1-6 任务 B 内的收拢，不新增章节，不重启全项目基础平台建设。
业务代码按教程由用户手写，除非用户明确授权当前步骤由助手执行。

## 9. 完成标准

- 所有本轮定义 code 唯一，资源键由显式 code 派生，两个语言资源键集完整。
- 中英文的 code、状态、业务扩展字段相同，只有文案和语言头变化。
- 并发交替语言不串话，重复响应对象独立，未知语言和缺键均安全兜底。
- 普通响应、MVC Advice、过滤器拒绝使用同一实现和本地错误定义。
- 保留认证身份绑定、no-store/CORS、主机信任和异常链规则，原测试不被弱化。
- 配置默认与覆盖正确，非法值在启动失败，安全上限没有重复来源。
- 最小相关测试、受影响模块及 mvn clean verify 通过；前端语言头接入运行
  npm test/build；验证 JAR 中语言资源完整。标注环境阻塞和跳过，不虚报真实登录。
