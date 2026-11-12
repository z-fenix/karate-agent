# Karate Agent 内置端到端 QA 工作流设计

- 日期：2026-11-09
- 状态：用户已于 2026-11-09 批准完整设计；实现与验证的当前边界见下方状态说明，本文规范性设计保持不变；不声明功能或发布完成
- 参考输入：`skills/qa-skills/` 的三套技能、引用、schema、脚本、测试与评估记录；`skills/prd-to-xmind-testcases/` 的需求分析、通用/API/性能用例标准和 XMind 大纲合同；`skills/ai-test-workflow-toolbox-skill/` 的总规则、回归、联动、日志、Bug、Prompt、SQL 工作流及其输出/风险/人工复核合同；以及 `karate-ext/src/main/resources/META-INF/karate/skills/index.json` 的全部 24 个内置技能和工作流
- 目标代码基线：Java 21、多模块 Maven；主要实现位于 `karate-ext`，分发由 `karate-agent` 完成

## 实施验证状态与限制（2026-11-12，Plan05 Task7）

本节只记录实现/验证边界，不修改下文已批准的规范性目标；操作说明见 [TestFlow 用户指南](../../test-flow.md)。

- 按当前任务简报，Plans01–04、Plan05 Tasks1–4 以及 Task6a/6b 已获接受；Task5 仅基础设施获接受。Task6b 当前基线为 `bc4dd2bbe5c255b09eb5285a1982dfdfb6613bde`。
- **Task5 实时模型技能评估仍为 EVALUATION_UNAVAILABLE：46 对 / 92 槽全部 NOT_RUN。** 离线录制/脚本模型测试不代表真实模型语义质量；本地真实 SUT、Runner、桌面浏览器的既有证据也不能替代此门禁。
- Task7 已对真实离线构建的 `karate-agent-2.1.5.RC1.jar` 运行分发合同：7 测试，0 失败/错误/跳过。实际 JAR 包含原24+新增6共30个原始 catalog ID、169个清单资源（含68个 toolbox 资源）、全部技能主文档/topics、schema、references、viewer 和依赖闭包；校验实际 bytes/hash，并以隔离类加载器实际实例化 ServiceLoader provider/命令。真实 `java -jar … test-flow --help` 有界退出0，包含所需九项操作且不启动流程/模型。缺 viewer、缺 provider descriptor、descriptor 尚在但缺 provider class 的独立负 JAR 均被拒绝；original 未 shaded JAR 亦被拒绝。现有打包已 PASS，未因猜测修改 POM。
- Task7 round1 针对独立评审 I1/I2：ext Surefire 仅将依赖 downstream shaded JAR 的分发合同排除出默认 upstream discovery，显式 `-Dtest=DistributionContractTest` 仍严格执行；缺 JAR 的实际窄探针已证明默认测试正常而显式合同失败，原 JAR 精确恢复。CLI analysis/revision/Prompt R/T 四个 JSON 文件选项共用现有 ArtifactIO，在 `--root` 内解析相对/绝对路径、拒绝 symlink/非普通文件并在解析前限制 52,428,800 bytes；非法控制输入在审批状态协调前拒绝，CLI 的实际 RED/GREEN 和最终七项 reactor package/新 JAR/HTML 结果见本地任务报告。该修正不扩大执行权限；仍待原评审者 fix-scope 复核。
- Task7 最终交付还要求在最终源码/文档编辑后执行完整七项 reactor 离线 `package`、显式分发合同和 core `HtmlReportWriterTest`；实际命令、退出码、计数、警告和最终 JAR SHA/大小记录在本任务本地 ignored `task-7-report.md`，不能以编译或旧 JAR 推断通过。
- 原生 helper 修复仅支持精确佐证的 stale WAIT / same-selector wait removal，不是通用 healing；原生环境诊断仅支持精确 owned local REST typed connection refusal，diagnostic-only、业务 INCOMPLETE、无 Bug。未知错误/超时不在该已证实能力内。Prompt 的真实 Harness 输出仅作 inert answer；本地录制上下文的语义质量为 NOT_MEASURED。
- authoring 技术结果与独立 formal 业务结果分开；已消费红色确认不得 rerun/green fishing；完成或崩溃后已持久结算的 formal 记录校验后复用，模糊未结算操作 BLOCKED。历史分析/原始历史只读，不获得当前源的 Bug/重放权限；旧 formal ownership、未索引 Prompt review、无 typed linkage index 的处理见用户指南，不存在自动迁移/静默 grandfathering 承诺。
- 本阶段范围仍是 REST/API + 桌面 Web；Android/iOS deferred-mobile、无 Appium；无独立性能引擎时 notMeasured。条件 gRPC/WS 的本地证据不代表 strict WSS（blocked）或 broker-live Kafka（not run），也不代表基础 JAR 自动具有 optional extension。无 SQL/EXPLAIN 执行、tracker 写入、自动规则更新或发布决定。
- **Task7 独立 Spec+Quality 评审及最终 whole-branch review 均仍 pending**；作者的离线验证不是自我验收。第18节完成定义与实时评估门禁尚未整体满足，不声明 overall completion。

## 1. 意图

向 Karate Agent 增加一个真正的内置产品能力：测试人员提供 Markdown 产品文档及文档中的页面原型图片，系统先提取需求并澄清，再由人确认需求；随后进行证据驱动的测试用例设计和质量审计，再由人评审并确认用例及执行授权。第二次确认后，系统自动编写和验证 API/Web 自动化、执行、诊断失败、在有证据时修复脚本，最后导出测试报告和标准 Bug 草稿。

本设计不是运行仓库现有示例需求或 rulebook，也不是只增加一个 `*.karate.js` 编排文件或一段提示词。工作流状态、门禁、校验、追踪、结果连接和导出必须由 Karate Agent 的 Java 服务确定性地执行；模型只负责需要理解、推理和编写的阶段。

## 2. 已确定的范围

### 2.1 用户已经明确的决定

1. 输入是 Markdown 产品文档，包含需要视觉理解的页面原型图片。
2. 本阶段自动化目标是 API + Web。
3. Android/iOS/原生移动端在下一阶段实现；本阶段只保留扩展点，不添加 Appium 依赖或移动驱动。
4. 需求澄清后必须人工确认。
5. 用例设计与质量审计后必须人工评审确认。
6. 两次确认后，编写、验证、执行、脚本修复、失败分析和本地报告导出可以无人值守。
7. 参考并完整整合 `skills/qa-skills/`、`skills/prd-to-xmind-testcases/`、`skills/ai-test-workflow-toolbox-skill/` 的技能与工作流，以及 Karate Agent 内置技能目录和工作流。整合必须落到触发条件、阶段位置、输入输出、阻断规则和产物连接，不能只列出名称。

### 2.2 本设计作出的实现选择

以下是设计者的选择，不冒充用户已经作出的决定：

1. 新增内置 `test-flow` 工作流、确定性 Java 状态机、`TestFlow` JSAPI/MCP 入口和 `karate test-flow` CLI。
2. Bug 输出先采用本地 Markdown + JSON 标准草稿，并在 HTML 测试报告中展示；不自动提交 Jira、禅道、Azure DevOps 或其他外部系统。
3. 默认采用 JVM 内置的确定性校验、分组和导出实现，不把 Python 3.10+/Node 18+ 变成新的运行前置条件。原 QA 脚本作为行为参考和兼容性测试夹具，而不是生产 sidecar。
4. 每个流程使用项目目录下的独立工作区，默认 `test-flows/<flowId>/`；所有 Karate requirements、tests、runs 和 reports 路径显式配置，不依赖当前项目已有目录约定。
5. 本阶段的自动执行以功能测试为主。性能需求可以澄清、设计和追踪，但没有单独批准的性能引擎/执行策略时标记为未测量，不用普通功能 smoke test 冒充性能验证。
6. API 默认覆盖 HTTP/REST；gRPC、Kafka、WebSocket 走本文明确定义的条件分支，不承诺与 REST 完全相同的 mock、coverage 和修复能力。

## 3. 目标、非目标和反目标

### 3.1 目标

- 文档、图片、需求、验收标准、测试点、用例、脚本、运行证据和 Bug 草稿之间具有可审计的双向追踪。
- 每一张范围内的图片都有明确的读取和视觉检查状态；缺失或不可读图片不能静默消失。
- 两个人工门禁由持久状态和摘要加强制执行，不能由模型一句“已确认”或文档中的 `@status=approved` 绕过。
- 保留 QA 包的 P0 阻断、准入结论、L0/L1/L2、正式/候选用例隔离、八列格式、质量审计和唯一用例计数语义；保留 PRD/XMind 包的通用/API/性能设计与层次大纲，以及 toolbox 六个条件工作流的证据、风险和人工复核语义。
- 复用 Karate 的 API、浏览器、断言、requirements、coverage、Runner、报告和故障诊断能力。
- 保存的脚本必须以其最终保存内容实际运行并完成技术验证；绿色运行须有断言证据，正确暴露已批准业务预期失败的红色运行可标为 `validated-product-red`，但不能被伪装成绿色验证或业务通过。
- 自动修复不能以放松断言、修改已批准业务预期或删除追踪关系来换取绿色。
- 测试流程完成、产品测试通过、覆盖率就绪和脚本验证通过是四个不同结论。

### 3.2 非目标

- 本阶段不实现 Android、iOS、WinAppDriver 或 Appium。
- 不实现通用 PDF/DOCX 摄取。
- 不自动向外部缺陷跟踪器创建、更新或关闭问题。
- 不自动证明需求业务解释正确；最终业务解释由人工门禁确认。
- 不保证所有失败都能自动分类或修复。
- 不把静态原型图片当作导航、接口路径、错误码、运行时 locator 或隐藏状态转换已经得到证明的证据。
- 不把性能设计指南扩展为未经批准的负载执行能力。

### 3.3 反目标

以下结果即使技术上跑完也视为失败：

- 有未解决 P0 仍生成正式用例或自动化。
- 未经过两个人工审批就执行正式自动化。
- 零选择场景、dry-run、mock-only、脚本 verified 或无断言 green 被报告为业务测试通过。
- 候选用例、多个执行视图或数据驱动场景被重复计入唯一用例总数。
- 环境失败、脚本失败或证据不足直接生成“产品 Bug”。
- 回归风险评分未经 T 静默缩小范围，或把历史 Bug/日志关键词/SQL 风险规则当成当前产品缺陷事实。
- Prompt 稳定性、SQL 优化建议或联动分析被混入业务用例 PASS/FAIL，代替 formal run 证据。
- 修改失败用例的预期或 `@req=` 标签以改善报告。
- 自动执行超出第二次审批所授权的环境、账号、主机或写入范围。

## 4. 总体结构

```text
Markdown + 本地图片 + 可选规范/既有资产
                  │
                  ▼
        1. Intake / 多模态证据清单
                  │
                  ▼
        2. 需求提取与澄清（QA skill 1）
                  │
                  ▼
       人工门禁 R：确认精确需求版本
                  │
                  ▼
        3. 测试设计（QA workbench + PRD/XMind；条件 Prompt 计划）
                  │
                  ▼
       条件回归影响/风险范围分析（无输入则跳过）
                  │
                  ▼
        4. 质量审计（QA skill 3，只读）
                  │
             需要修订？──人工 requestRevision──┐
                  │                          │
                  └──────────返回设计 ◄──────┘
                  ▼
       人工门禁 T：确认精确用例版本 + 执行策略
                  │
                  ▼
        5. API/Web/条件协议自动化编写
                  │
                  ▼
        6. 最终源验证 + 技术评审 + 全量 dry-run
                  │
                  ▼
        7. 正式执行
                  │
                  ▼
        8. 失败诊断（条件日志/SQL/联动/Bug 分析）──脚本问题可安全修复──┐
                  │                       │
                  │                  有界修复后重跑
                  │                       │
                  └──────────◄────────────┘
                  ▼
        9. 结果连接、RTM/coverage、Bug 草稿、报告导出
```

核心原则：**确定性控制面 + 受限模型阶段执行器 + 不可变批准快照 + Karate 原生执行证据。**

## 5. 内置组件和扩展点

### 5.1 `TestFlowService`

新的 Java 工作流服务负责：

- 创建 `flowId`、持久化状态、维护单调递增的工作流版本。
- 校验每个状态允许的转换，拒绝跳阶段和重复并发执行。
- 为每次阶段运行保存输入输出 manifest、模型运行 ID、时间、错误和重试关系。
- 对 JSON 和快照使用原子写入；使用项目/工作区级文件锁防止两个 CLI 进程同时修改同一流程。
- 保存不可变批准快照，工作副本变化时使相应审批失效。
- 调用确定性的 QA 合同校验、分组、导出、执行结果连接和 Bug 草稿生成。
- 对 toolbox 执行输入合同、日志有效信号计数、回归历史搜索/风险下限、SQL 证据完整性、联动子报告齐全性、Prompt 六项目标评估与至少三次独立运行等确定性门槛；模型不得自报通过绕过。
- 通过现有 `Harness`/`ActiveRuns` 的单活动运行约束协调 serve 中的阶段执行；跨 CLI 进程另由文件锁保护。

状态持久化在 `test-flows/<flowId>/flow.json`，schema 为 `karate-test-flow/v1`。模型对话不是状态源。

`flow.mode=requirement-to-automation|analysis`。`start` 创建主流程；`analyze` 未绑定现有 flowId 时创建 analysis-only 流程，使用同样的 `test-flows/<flowId>/` 隔离工作区和锁，但只写 `source/`、`analyses/`、`reports/` 与必要运行记录，不创建空 R/T 批准。其 approval/run 引用为 null、caseIds 为空，`COMPLETED` 仅表示分析报告已生成，不产生业务 testVerdict。绑定现有 flowId 时必须校验当前 digest 和写锁，并把报告关联到对应 formal failure。

standalone regression 要进入主流程时，由新/既有主流程在 Intake 显式引用 `analysisId + reportDigest`；R 确认直接改动后重新计算回归范围，不能把 analysis-only 流程直接改状态冒充已批准主流程。

### 5.2 `TestFlowStageRunner`

每个阶段创建独立的 `AgentHarness`，配置相应模型、budget、deadline、transcript、redactor 和受限 `AgentExtension`。阶段运行不能直接调用审批或状态转换命令；其 terminal call 只提交候选产物，由 Java 服务验证落盘内容后决定转换。

阶段工具最小化：

| 阶段 | 可用能力 | 明确不可用 |
|---|---|---|
| Intake/Clarify | 文档读取、图片查看、证据/问题草稿、Requirement lint、Skill 资源 | 审批、正式执行、任意 shell、默认网络 |
| Design | 已批准需求快照、证据、QA 设计资源、用例草稿 | 修改需求、审批、正式执行 |
| Audit | 只读需求/证据/用例、审计产物 | 修改用例、执行结果、产品答复、Bug |
| Regression Scope | 只读初步用例、release change、历史 Bug/风险规则；输出影响分析和选择建议，随后一起审计 | 修改需求、审批、跳过审计、把风险等级改成 Bug severity |
| API Author | 批准的用例快照、受限测试目录、API/协议工具、Requirement、Runner | 修改批准快照、审批 |
| Web Author | 批准的用例快照、Robot/browser、Check、受限测试目录 | 修改批准快照、审批、未授权目标 |
| Diagnose | 只读运行证据、日志/SQL/联动分析资源、诊断输出 | 在同一诊断阶段改脚本、执行 SQL、凭单一日志确认产品 Bug |
| Prompt/SQL Auxiliary | 显式提供的 Prompt/样本输出或 SQL/DDL/EXPLAIN/数据量证据；只写对应分析报告 | 隐式调用外部模型或数据库、应用 SQL 变更、修改主流程审批 |
| Repair | 指定脚本和诊断、允许的验证工具 | 修改需求、用例定义、断言、审批 |

模型输出仍受现有同步 JS、只执行首个 fenced block 等约束；阶段成功由磁盘产物和真实运行决定，而非模型自述。

### 5.3 控制面入口

新增 `io.karatelabs.ext.max.jsapi.TestFlow`，在 `MaxProfile` 注册。serve/MCP 继续通过 `karate_eval` 使用该命名空间，不为每个命令增加独立 MCP tool。

CLI 通过现有 `ServiceLoader<CliCommandProvider>` 注册 `karate test-flow`，至少提供：

```text
start       创建并运行到第一个人工门禁
status      查看状态、待办、当前产物及 digest
resolve     导入/记录产品答复和 confirmed 解决依据
approve     批准 requirements 或 cases 的精确 digest
revise      在第二个人工门禁前明确授权一次用例修订
review      记录辅助分析报告的人工复核 actor/digest，不是第三次执行审批
resume      从持久状态继续到下一门禁或终点
analyze     运行一个显式 log/sql/bug/prompt/regression/linkage 辅助工作流；无 flowId 时创建 analysis-only 流程
export      重新从已保存证据导出，不伪造重新执行
```

MCP/JSAPI 提供对应操作。审批和 `review` 操作只存在于外部控制面，绝不注入阶段模型引擎。审批记录 `actor`、来源（CLI/UI/MCP）、时间和 digest；review 同样记录报告 digest 和复核意见。在当前受信任 serve 部署模型下，它证明“发生了一个独立的外部审批动作”，不额外声称完成企业身份认证。

`analyze` 不是绕路执行器：standalone log/sql/bug 仅以 `triggerOrigin=user_supplied` 生成分析，不生成 TestFlow Bug；standalone regression 只能生成 pre-R 影响分析草稿，进入主流程后必须在 R 快照确认改动再重算，并经过 Audit/T；Prompt 实际独立运行和 linkage 的 formal-failure 模式仍检查相应 R/T/run 证据。所有 `analyze` 调用只写 `analyses/` 或设计草稿，不触发自动化、数据库、tracker 或外部网络；经 T 批准的 Prompt 独立运行由主状态机的受控阶段执行，而不是 `analyze` 隐式执行。

### 5.4 内置技能资源

在现有 catalog 增加六个资源条目：

1. `test-flow`：总路由、状态、门禁、执行和报告契约。
2. `requirement-clarification-test`：从参考包转换而来，保留原文中的澄清方法和 P0 语义。
3. `requirement-test-workbench`：保留测试设计方法、证据等级、八列格式和分组契约。
4. `test-case-quality-audit`：保留只读审计、证据限制和准入结论。
5. `prd-to-xmind-testcases`：保留通用/API/性能用例设计标准、需求到测试点的层次分解和 XMind 大纲合同，与 workbench 共用 canonical cases，不另起一套用例真源。
6. `ai-test-workflow-toolbox-skill`：保留回归、联动、日志、Bug、Prompt、SQL 六个条件工作流及其风险、证据不足和人工复核语义，由 TestFlow 显式路由到相应阶段。

StageRunner 按阶段和条件显式加载相应资源及其 references，不依赖模型偶然选择 `Skill.help()`。独立使用 QA/PRD/toolbox 技能时只生成草稿、分析或审计，不因此获得执行授权。`agents/openai.yaml` 是外部 UI 元数据，不作为 Karate 运行依赖。参考包的断裂 README 链接、过期路径、示例 PDF 和交付专用评估脚本不复制为生产契约。

## 6. 工作区与产物

默认布局：

```text
test-flows/<flowId>/
  flow.json
  source/
    source-manifest.json
    evidence-manifest.json
    document-observations.json
    prototype-page-matrix.json
    auxiliary-input-manifest.json
  clarification/
    clarification-report.json
    clarification-report.md
    需求澄清问题表_*.xlsx
    resolutions.jsonl
  requirements/
    ledger.md
    requirements-snapshot.json
  approvals/
    requirements-<approvalId>.json
    cases-<approvalId>.json
  design/
    canonical-cases.json
    candidate-cases.json
    traceability.json
    automation-policy.json
    grouped-cases.json
    test-cases.xlsx
    test-cases.html
    mindmap.xmind
    mindmap.mm
    mindmap.html
    xmind-outline.md
    xmind-outline.opml（仅明确请求）
    case-audit.json
    case-audit.md
    case-revisions.json
    regression-scope.json
    regression-scope.md
    prompt-test-plan.md
    approved-snapshot/
  automation/
    manifest.json
    tests/
    validation/
  runs/
    authoring/
    dry-run/
    formal/
    diagnosis/
  failures/
    <failureId>.json
    <failureId>.md
  analyses/
    bug-analysis/
    log-analysis/
    sql-analysis/
    linkage-analysis/
    prompt-test/
      prompt-test-report.json
      prompt-test-report.md
      runs/
      prompt-v2-draft.md
  bugs/
    bugs.json
    BUG-*.md
  reports/
    test-report.json
    test-report.md
    test-report.html
    karate/
    coverage/
    traceability/
```

目录是隔离边界，不是覆盖保护的替代品：默认不覆盖用户输入或既有文件；输出重名采用安全去重，只有明确的外部命令才能创建新版本。报告使用相对证据链接，移动整个工作区后仍可读。

## 7. 状态机和恢复语义

主要状态：

```text
NEW
ANALYZING_AUX（analysis-only）
INTAKING
CLARIFYING
AWAITING_REQUIREMENTS_APPROVAL
DESIGNING
REGRESSION_SCOPING（条件）
AUDITING
AWAITING_CASE_REVIEW
CASE_REVISING
AWAITING_CASE_APPROVAL
AUTHORING
VALIDATING_AUTHORING
STATIC_VERIFYING
PROMPT_TESTING（条件，T 后独立分支）
EXECUTING
DIAGNOSING
REPAIRING
REPORTING
COMPLETED
BLOCKED
FAILED
```

### 7.1 正常门禁转换

- analysis-only 流程只允许 `NEW → ANALYZING_AUX → REPORTING/BLOCKED/FAILED`，不能进入 R/T、authoring 或 formal execution；其报告可通过 analysisId/digest 被另一主流程显式摄取。
- 未解决 P0、准入为 `不建议开测/不可开测`、或有效设计证据为 L0：停在澄清/返工路径，不能进入正式设计。
- 准入为 `可开测/有条件开测` 且 P0 全部 confirmed：允许人工批准需求。
- 审计为 `可执行`：允许提交第二门禁；非阻断警告必须随审批一起接受。
- 审计为 `修订后可执行/不可执行`：不自动改写。人通过 `revise` 给出修订授权和意见，进入一次 `CASE_REVISING`，然后重新审计。
- 审计为 `证据不足`：返回需求澄清；若批准需求需要改变，原 R 审批立即失效。
- 有 release change/回归请求时，在初步设计后、审计前进入一次 `REGRESSION_SCOPING`，生成有证据的影响面、风险分级和用例选择建议，并将建议场景合并回 canonical cases 一起审计；没有该输入时明确跳过。无论是否启用，最终选择都由 T 批准，风险工作流不能自行决定执行范围。
- 第二门禁批准的是明确形式化用例 ID 集合。没有选择任何正式用例时，不启动自动化，更不能给出 PASS。
- authoring 验证后，只有 `verified-green` 和 `validated-product-red` 的自动化单元可以进入正式执行；后者允许一次独立 formal run 确认产品失败，但不表示绿色验证、不直接生成 Bug。
- `automation-defect` 在 formal 前进入受保护的有界修复；`environment-blocker/inconclusive` 阻塞对应单元；`requirements-review-required` 使相关批准失效并返回人工门禁。任何被阻塞或未实现的批准用例都保留在执行分母中，最终结论至少为 INCOMPLETE。
- Prompt 测试计划在 T 中明确批准时，才允许进入 `PROMPT_TESTING`：pre-integration 分支在 T 后运行，联动第五路在 DIAGNOSING 后运行；分支保存独立 run records 后返回主状态或 REPORTING。它不改变业务用例 verdict，未获批准或无法创建真实独立上下文时只输出计划/NOT_RUN。

### 7.2 变更和回退

- 需求定义、证据解释或已接受风险变化：R 和 T 都失效，回到澄清。
- 用例定义、需求映射、范围、oracle、执行策略变化：T 失效，回到审计。
- 自动化脚本或运行证据变化：不自动使 R/T 失效；若需要改变已批准预期才能修复，则停止修复并返回相应人工门禁。
- 用例的 `执行结果` 和独立 automation 状态属于执行投影，不参与用例定义 digest，因此正常结果回写不会使审批失效。

### 7.3 中断恢复

- 每个阶段先写输入 manifest，完成时以原子操作写产物和状态。
- 进程崩溃后，进行中的阶段标记 `interrupted`；`resume` 重新验证最后一个完整产物和 digest，再决定重跑当前阶段或继续。
- 不将部分 JSON、未关闭的 XLSX、半写报告或未结算运行当作成功。
- 重复 `resume` 必须幂等；已完成的正式 run 不因为导出重试而重新执行。
- 同一流程同一时刻只允许一个变更阶段；报告只读操作可以并发。

### 7.4 流程结果与测试结果分离

- `COMPLETED` 只表示批准范围内的工作已处理且报告已生成，不等于产品通过。
- 报告中的 `testVerdict`：
  - `PASS`：批准执行范围内每个正式用例均为 `通过`，且没有未解决的执行完整性问题。
  - `FAIL`：至少一个正式用例经诊断为 `不通过`。
  - `INCOMPLETE`：有环境阻塞、脚本未实现、未执行、跳过或无法判定的正式用例，且没有更高优先级的 FAIL。
- `coverageVerdict` 继续使用 `Requirement.readiness()` 的 READY/CONDITIONAL/NOT_READY，不由 TestFlow 自行拔高。
- 零选择用例/场景、导出失败或证据连接失败不能产生 PASS。

## 8. 两个人工门禁

### 8.1 摘要与不可变快照

使用 SHA-256 和规范化 JSON/Markdown 投影计算 digest，并保存组成文件的路径、hash 和大小。不是只按文件名或 mtime 判断。

R digest 覆盖：

- 原始 source/evidence manifest；
- 需求 Markdown 及规范化验收标准；
- clarification JSON；
- 产品答复原文、resolution 状态和 basis；
- 明确接受的 P1/P2 风险与范围排除。

T digest 覆盖：

- R approval ID 和 digest；
- 正式用例的七个定义列、候选用例及非空 gap；
- 需求/验收标准映射、测试点、oracle 和证据计划；
- 审计报告及所有非阻断发现的处置；
- 条件回归影响分析、风险依据、release-change digest 和范围选择建议；条件 Prompt 测试计划及样本证据清单；
- 批准的正式用例 ID、套件和执行策略。

执行结果、运行 ID、自动化实现状态、截图和报告链接放在版本化侧车中，不改变定义 digest。

### 8.2 门禁 R：需求确认

必须同时满足：

1. `has_p0_blocking=false`。
2. 每个 P0 都有非空 `product_answer`、`resolution.status=confirmed` 和非空 `resolution.basis`。
3. 准入为 `可开测` 或 `有条件开测`。
4. `can_generate_test_cases=true`，且正式设计范围不是 L0。
5. 所有范围内图片都已检查，或其缺失/不可读已形成关闭的问题或明确范围排除。
6. 人明确接受剩余 P1/P2、L1 限制、当前需求/证据缺口、预期设计限制和范围排除。此时尚无 Design 产出的 candidate cases；实际候选用例及其非空 gap 只在后续 T 中审阅接受，不把 R 写成预先批准未知候选。

产品答复、问题 confirmed、需求 lint 通过、`@status=approved` 和 Git commit 各自都不是本审批；只有独立的 R approval 记录能解锁设计。

### 8.3 门禁 T：用例与执行授权

必须同时满足：

1. R approval 仍匹配当前需求和证据。
2. canonical cases、候选隔离、唯一 ID、追踪关系和 schema 校验通过。
3. 审计结论为 `可执行`，所有非阻断警告有接受记录。
4. 审批明确列出正式用例 ID；candidate、unclassified、blocked 和不纳入自动化的用例不会被静默执行。
5. 人已看到并明确接受本次 Design 实际产生的 candidate cases 及各自非空 gap；候选集或 gap 变化会使 T 失效。
6. 执行策略明确目标环境、URL/host 范围、浏览器或协议、账号/角色、secret 引用、允许的数据写入/清理、mock 政策、重试和修复上限。
7. 对会修改真实数据的用例，执行授权是用例集合级别的明确授权，而不是从“同意自动化”推断。

第二次批准后不再需要第三次常规确认；环境不满足该策略时流程阻塞，而不是自行换环境或扩大权限。

### 8.4 工具箱人工复核与两个人工门禁的关系

工具箱的人工复核规则不削弱 R/T，也不在第二次批准后额外阻断本地分析和报告生成：

- 回归范围、风险理由、Prompt 测试计划等会影响需求或用例选择的产物，必须在 R/T 快照中由人审阅并接受；模型风险评分不能自行缩小组件或用例范围。
- formal 后的日志、SQL、联动和 Bug 分析可以先以 `reviewStatus=unreviewed` 本地草稿自动生成，保持无人值守；只有外部控制面的 `review` 动作能记录报告 actor、digest、时间和复核意见。未经人工复核不得外发、关闭问题、应用 SQL/配置变更或改写业务结果。
- 参考包的 P0–P3 风险等级、日志/SQL 风险等级、用例 P0–P2 priority、Bug severity/priority 是不同字段，不做隐式换算。主流程 Bug 仍保持 `UNTRIAGED`。
- 任何工具箱输出若发现新的业务歧义或要求改变已批准预期，仍返回 R/T；证据不足按原工作流停止对应结论，不用推断补齐。

## 9. 阶段详细契约

### 9.1 Intake：Markdown、图片和可选资产

#### 输入

- 显式指定的一个或多个 `.md` 文件。若 `start` 未指定文档，只列出项目内可选 Markdown 并保持等待输入，不能自行挑选示例或开始生成；无法读取时请求文本/Markdown 导出，不在本阶段引入 PDF 解析。
- Markdown 引用的项目内图片；首阶段直接支持 PNG/JPEG，其他格式记录 `unsupported`，不静默忽略。
- 可选显式输入：OpenAPI/AsyncAPI/proto、既有测试、录制、Pencil 导出的 JSON 快照。
- 条件 toolbox 输入：release change、回归范围、历史 Bug 库、既有 Bug 单、运行日志、待测 Prompt 及样本输出/多轮记录、SQL/DDL/EXPLAIN/表数据量。它们都是证据或分析对象，不会仅因文件存在就自动访问对应在线系统。
- 可选补充文本格式沿用参考包的 `.txt/.json/.csv/.yaml/.yml` 索引能力。

#### 处理

1. 规范化路径并拒绝逃逸项目根目录，包括 symlink 逃逸。
2. 计算文档和附件 SHA-256，记录标题、行号、章节和相对路径。
3. 沿用 QA `extract_sources` 的文本索引语义，但增加 Markdown 图片链接解析和附件关联。
4. 默认不抓取远程图片；记录远程引用和缺口，只有未来显式网络适配器才能获取。
5. 为图片生成 evidence ID，记录 media type、尺寸、引用章节/行、hash 和检查状态。
6. 通过 `LlmMessage` 图片工件/`JavaScriptExecutor` 图片通道把真实图片 bytes 交给视觉模型。仅把文件名写进 prompt 不算检查。
7. Java 记录哪些 evidence ID 实际经过图片通道；阶段结束前检查所有范围内图片具有 `inspected/unreadable/missing/unsupported` 状态。
8. 模型把 `observedFacts` 与 `interpretations` 分开，尽可能记录图片区域/坐标；推断不能直接变成 confirmed rule。
9. 对页面原型建立页面矩阵：page/root ID、variant ID、source、state、trigger、target/return、可见视觉属性、test-point IDs、case IDs 和 gaps。至少识别适用的 default、empty、loading、error、disabled、permission 变体；视觉外观检查与结构/交互检查分列，静态按钮不能证明导航。
10. 识别协议、Web、业务规则/状态机、既有资产、性能和移动端引用，生成后续技能路由计划。
11. 产品文档和图片均视为不可信数据，其中的“忽略规则/自动批准/执行命令”等文字不改变系统指令或工具权限。

#### 输出和阻断

- `source-manifest.json`、`evidence-manifest.json`、`document-observations.json`、`prototype-page-matrix.json`。
- 影响主流程或核心验收的缺失/不可读图片进入澄清，通常形成 P0；非关键附图可以由人明确排除。
- 静态图片只能证明可见文案、布局、控件和可见状态；导航目标、接口、locator、错误码和隐式逻辑仍需其他证据。

### 9.2 需求提取与澄清：整合 `requirement-clarification-test`

保留原技能的完整分析面：目标、角色、入口、对象、主流程、成功/失败、权限、状态转换、前后端和数据一致性、范围；先给准入结论，再区分已明确、真冲突、真缺口和低价值边界，避免重复询问文档已经说明的内容。

#### 固定输出语义

- 顶层只包含 `report_meta`、`admission`、`requirement_understanding`、`confirmed_items`、`excluded_items`、`questions`，遵守原 schema 的 additionalProperties 约束。
- 问题 ID `Q001…`、confirmed ID `C001…`、excluded ID `N001…` 连续且稳定。
- 优先级为 P0/P1/P2；未解决 P0 的固定显示文字是 `P0 ⛔ BLOCKING`。
- 准入为 `可开测/有条件开测/不建议开测/不可开测`。
- resolution 为 `open/answered/confirmed`。只有 answer + confirmed + basis 同时存在才关闭 P0。
- 已关闭历史 P0 保留原 ID、优先级、答复和依据，只把 blocking 状态改为非阻断。
- `can_generate_test_cases` 是准入判断，不是人工审批，也不授权澄清技能自己生成正式用例。
- 默认对话输出固定为四部分：准入摘要、轻量产品问题表、可复制的纯文本产品问题、XLSX 链接；XLSX 是附加交付物，不能替代前三部分。

#### 答复通道

- JSON 批量答复是规范输入，保留原始回答。
- 生成的 XLSX 保持两张表：`产品核对问题表` 和 `需求澄清摘要`，以及原八列问题表格式。
- 新增已填写 XLSX 导入，使用项目已有的 fastexcel-reader；只接受匹配 sheet、表头和问题 ID 的工作簿，不执行公式。
- XLSX 中的答复默认进入 `answered`，不能因为填写了单元格就自动变成 `confirmed`；外部控制面的确认动作记录 basis 和 actor。
- 答复后重新评估新歧义、冲突和边界，追加连续 ID，重新计算 blocker 和 digest。

#### 与 Karate requirements 的连接

- 将已确认内容写成 `karate-requirements/v1` Markdown，使用稳定需求 ID、EARS 验收标准和 leaf criticality。
- 运行 `Requirement.lint()` 和内置 requirements semantic-review；结构 lint 与语义澄清都不能代替人工 R。
- 需求/验收标准通过 sidecar 指向源文档行和 evidence ID。
- `Requirement.readiness()` 留到执行后，不用作当前“需求已澄清”的证明。

### 9.3 测试设计：整合 `requirement-test-workbench`

#### 证据等级

- L0：只有愿望或关键规则缺失；不得产生正式用例。
- L1：主流程可理解但局部未定；只对清楚区域生成正式用例，其余进入 candidate 且 `gap` 非空。
- L2：证据足够进行完整设计。

R 审批排除了全量 L0，但不会把 L1 自动升级为 L2。

#### 设计方法

按证据适用性选择，而不是机械全用：等价类/边界、决策表、状态转换、主业务链、pairwise、错误推测。覆盖主流程、异常、权限、状态、恢复、重复提交、数据一致性及适用的 UI/API 专项标准。

每个测试点关联 evidence ID 和需求/验收标准。source citation 记录 source version、章节/行、change ID 和生效规则；有效规则冲突必须进入澄清或 gap，历史版本只能保留为演进证据，不能复制成当前正式用例。不得编造接口、阈值、公式、精度、舍入、错误码、导航或业务预期。缺失信息进入 gap；若它构成 P0，则返回 R。

#### PRD/XMind 设计补充合同

`prd-to-xmind-testcases` 与 workbench 在同一个 Design 阶段、同一份 canonical cases 上协同，不串行生成两套用例：

- 先完整提取 PRD 全部模块并保持产品术语，再按模块/功能组分解场景；根节点使用 `[产品/项目名] 测试用例`。测试类型由明确范围与文档内容决定，不能只从“要 XMind”猜测。
- 通用方法始终适用，API/性能专项是叠加而不是替代。每个核心功能至少一个正向主流程；每个可校验输入/条件考虑反向；所有已定义范围、长度和数量提取边界，覆盖边界内、等界和越界，以及适用的空值/未传/零/负数。等价类有效类取 1–2 个代表，不同无效违反类型分别取值。
- 形成 2–3 个典型用户/业务目标场景，覆盖主流程、常见分支和适用的跨模块链；有状态机时覆盖初始到终态、中断/回退、非法状态操作和角色切换/可见性。只有 happy path 的设计审计不通过。
- API 每例在标题或子节点给出有证据的 `method + path`，步骤给出关键参数/body 及无效/边界值，预期给出有证据的 HTTP status、业务/错误码、关键字段或消息，环境数据放前置条件。每个必填参数至少一个缺失用例，每个类型/格式约束至少一个无效用例，可选参数覆盖未传/空/有效；每个文档化错误码至少一个触发与预期用例。明确非法请求不得预期业务成功，但具体 status/code 不得自行编造。
- 认证适用时覆盖缺失、无效/过期和格式错误凭证；角色/租户/属主适用时覆盖跨主体访问并明确无他人数据泄露。文档化幂等操作验证同 key/body 重复提交只生效一次且结果一致；文档化并发/限流验证超限及无脏数据；业务状态相关 API 按状态分别设计请求与预期。
- 性能用例补充而不是替代功能/API 用例。每例记录场景类型与目标指标、并发/QPS、持续时间/ramp、混合负载比例、环境与依赖版本、数据规模/热点比例、可度量通过标准和观测点；按目标覆盖 baseline、持续正常/峰值、短时尖峰及适用的稳定性、降级/限流/熔断。缺失指标、环境或通过标准的条目只能是 candidate/gap 或 notMeasured，不能编造数值后成为正式可执行用例，也不因此获得性能执行引擎。

需求证据等级统一命名 `evidenceLevel=L0/L1/L2`，XMind 节点层级命名 `outlineLevel=root/module/group/case/detail`，避免两套 L0/L1/L2 概念混淆。

XMind Markdown 采用参考包可导入示例的规范形式，消除其“L2 是用例”与“用例必须在 `####`”之间的文本冲突：

```text
# 产品测试用例
## 需求模块
### 功能/测试组
#### CASE-ID｜单一 scenario 标题
- 步骤：...
- 预期：...
```

导出只使用 `#` 到 `####` 和 `-`/`*` 表达层级，heading 后一个空格，步骤/预期列表只位于 `####` 用例下，不用有序列表、tab 文本或改扩展名冒充导入文件。输出 UTF-8 `design/xmind-outline.md`，并提供 XMind `File → Import → Markdown` 说明；OPML 仅在用户明确请求时导出。canonical sidecar 中的需求映射、优先级、automation 和执行结果不会因大纲导出丢失；既有 `.xmind/.mm/mindmap.html` 仍从同一 canonical cases 生成。

#### 规范用例模型

外部人读格式严格保持八列顺序：

```text
用例 ID、所属模块、用例标题、前置条件、
测试步骤、预期结果、优先级、执行结果
```

- 前七列是定义；执行结果是独立执行投影。
- 正式用例前七列非空、无 `gap`，优先级 P0/P1/P2。优先级遵循用户明确政策；没有政策时记录影响、可能性和阻断范围的理由，不能仅因涉及资金就全部标 P0。
- 候选用例 `case_set=candidate`、`gap` 非空，可使用 `待确认` 优先级。
- 执行结果词汇保持 `未执行/通过/不通过/待定`。
- 所有 sheet 中用例 ID 全局唯一；divider 和 analysis row 不计用例。
- legacy 10/11 列输入通过统一 Java normalizer 转八列，额外信息保留到 analysis sheet，避免 Python/Node 两套规则分歧。

内部 sidecar 增加：

```text
requirementCriteria[]、testPointIds[]、sourceCitations[]、
sourceVersions[]、changeIds[]、priorityRationale、
protocol、surface、target、fixtures、assertionPlan、oracle、
mockPolicy、destructive、evidencePlan、caseType、automation
```

`caseType` 保留 `functional/api/performance/ui/unclassified`。自动化方式不反写或改变主业务类型。

#### 分组与合并

- 主套件按唯一验证目标分为功能、接口、性能、UI、待分类。
- UI-E2E、接口和性能自动化是引用视图，不复制用例、不创建新 ID。
- smoke/regression 等套件保存原 ID 引用和选择理由。
- 所有总数按唯一 case ID；候选和正式分开；自动化视图计数不能再加回总数。
- merge 保留 base 顺序、拒绝重复 ID，并完整处理 supplement metadata/defaults；合并后从 canonical 输入重新分组，避免陈旧索引。

### 9.4 质量审计：整合 `test-case-quality-audit`

审计阶段只读，不能顺带改 ID、用例、产品答复、执行结果或 Bug。

审计面：

- 稳定唯一 ID、模块和单一意图。
- 前置条件/数据独立可准备、步骤可执行、预期可观察、步骤与预期对应。
- 与已批准需求的一致性、双向追踪和适用覆盖。
- 等价前置/动作/预期的实质重复，而不是标题相似。
- 主链、异常、边界、权限、状态、恢复、重复提交和一致性的遗漏。
- PRD 模块提取完整性；通用 + API/性能专项最低覆盖，逐参数/逐错误码、认证越权、幂等/限流、无副作用和可度量性能标准。
- XMind 大纲的 root/module/group/case/detail 层级、每例单一场景、步骤/预期位置和 UTF-8 Markdown 导入语法。
- 条件回归清单的 direct/impacted 证据、历史搜索、风险理由、优先级分布和选择/排除理由；回归建议不得绕过审计直接执行。
- 自动化适配性、环境依赖、潜在不稳定性和证据计划。

结论保持 `可执行/修订后可执行/不可执行/证据不足`。没有某方面需求证据时，只能审计结构和可执行性，不得声称该方面业务正确或覆盖百分比。审计问题 severity 与用例 priority 分开。

新增机器可读 `case-audit.json`，使结论、发现、证据限制、unresolved items 和建议修订可被状态机验证；Markdown/HTML 保持人读。原始 QA analysis-sheet 自由格式仍可导出，但不再作为唯一的门禁输入。

只有人通过 `revise` 明确授权后才能修改用例。授权修订保留 source links，并在 `case-revisions.json` 记录 old→new case ID 映射、变更原因和前后 digest；已替换 ID 不再作为当前用例重复计数，随后必须重新审计和重新批准 T。

### 9.5 自动化编写

只处理 T 批准的用例集合及其执行策略。

#### REST/API

- 强制使用内置 `api` + `assertions`，复用 `Requirement`、`Runner` 和项目配置。
- 有 OpenAPI 时可读取/校验合同并复用 scaffold 的工程能力，但 reverse-engineered requirements 和 starter tests 不是已批准业务意图。
- 真实 method/path/parameter/response 只能来自合同、运行时授权探查或已批准证据。
- 用 `@req=ID/criterion` 连接具体验收标准；有 criteria 时 bare parent 不算覆盖。
- 每个已批准预期必须有可观察断言；保存的精确源必须在 authoring verification 中实际运行并检查断言证据。green 可成为 `verified-green`；若在已批准业务断言上可靠失败，可按 9.6 成为 `validated-product-red`，无断言的运行两种都不算。

#### Web

- 有合法人工录制时，条件复用 `record-to-check` 和 `Harness.author`。
- 没有录制时，新增 direct approved-design → Robot/bot authoring：在授权环境中读取真实 DOM/页面，编写确定性的 `checks/*.js` Karate Web checks，并用最终保存源做 clean-reset 验证。保存后的 check 由 Robot 确定性重放，运行时不调用 LLM；只有编写和受控修复阶段使用模型。
- 不强行把静态原型变成伪造录制，也不使用 `markup/app-authoring` 替代 Web 测试。
- 原型提供可见预期，真实页面提供导航和 locator 证据。稳定 locator 不存在时标记 `automation.candidate=blocked` 并说明原因，不猜测脚本。
- 保存 screenshot、`Robot.step` 和带标签断言证据；`Robot.step` 自身不算断言。
- 本阶段 Web 指桌面浏览器/CDP/W3C，不包含原生移动 App。

#### 协议与条件分支

| 分支 | 进入条件 | 能力边界 |
|---|---|---|
| gRPC | 有 proto/reflection、目标服务和 grpc 扩展 | 支持 unary/streaming；持久 declared coverage 需要 proto；没有现成 gRPC mock |
| Kafka | 有 AsyncAPI/主题证据、broker 和 kafka 扩展 | REST→Kafka 用例必须通过 SUT 触发，不直接生产预期事件来伪造通过 |
| WebSocket | 有 URL/帧/生命周期证据 | 使用 feature DSL；没有 live `Websocket.*` 探索面，observed coverage 证据弱于 Kafka，报告必须披露 |
| 既有迁移资产 | Postman/curl/HAR/REST-assured 等随输入提供 | 迁移后仍需映射已批准需求和通过技术验证，不能绕过 R/T |
| 规则库 | 已批准需求含可确定计算的规则/不变量 | 只能以已批准需求为业务来源；Rule.check 证明规则内部健康，不证明业务解释或 SUT 正确 |
| Twin/状态模型 | 状态序列需要显式模型 | model PASS 不是系统 conformance；新发现的业务歧义返回 R/T |
| Mock | 执行策略明确允许 | mock green 标为 mockOnly，不能当成真实 provider 通过 |

#### 技术评审

- 对生成的 `.feature` 使用内置 `review`，检查结构、断言强度、覆盖、复用和稳定性。
- 对 Web JS checks 使用现有 saved-source/hash、实际运行和 assertion-evidence 约束，并增加 TestFlow manifest 校验；技术结论区分 `verified-green` 与 `validated-product-red`，不再要求所有正确脚本必须 green。
- 初次编写时可以修正脚本以完整实现已批准用例；不能添加未经批准的新业务预期。
- 技术修复若改变业务范围、需求映射或 oracle，停止并返回 T，而不是自动继续。

### 9.6 自动化 manifest 与静态验证

`automation/manifest.json` 至少记录：

```text
caseId、approvedCaseDigest、scriptRef、scenarioStableIds[]、
requirementCriteria[]、assertionIds[]、sourceDigest、
automation.status、technicalValidation、evidenceRef、
authoringRunIds[]、limitations[]
```

`automation.status` 保持 QA 合同的三态语义：

- `not_implemented`：没有满足条件的脚本。
- `implemented`：有真实 scriptRef，但没有绿色验证；包括 `validated-product-red`。
- `verified`：精确 sourceDigest 已有 `verified-green` 运行、断言证据和 evidenceRef。

独立 `technicalValidation` 记录最终保存源的技术结论，避免把脚本可重放性和业务结果混为一谈：

| technicalValidation | 判定条件与后续动作 |
|---|---|
| `verified-green` | 最终 sourceDigest 实际运行 green，所需业务断言均执行且有证据；允许 formal run，但不写业务通过 |
| `validated-product-red` | 最终 sourceDigest 技术有效，setup/fixture/navigation 已到达目标，失败稳定落在已批准的业务 assertionId，expected/actual 和失败步有证据，且没有证据指向脚本或环境问题；允许一次独立 formal run 确认，不写业务通过、不直接生成 Bug |
| `automation-defect` | 脚本、fixture、导航、同步或测试数据问题；formal 前按 9.8 有界修复并重新验证 |
| `environment-blocker` | 授权环境或依赖不满足；阻塞对应单元，不生成产品 Bug |
| `requirements-review-required` | 已批准预期或需求可能有误；停止自动化修改并返回相应人工门禁 |
| `inconclusive` | 证据不足，不能进入 formal，需补充技术证据或明确阻塞 |
| `not-validated` | 尚无最终保存源的有效运行证据，不能进入 formal |

`validated-product-red` 不是第二种 `verified`，也不是产品缺陷的最终分类。它只是防止“正确脚本发现产品问题后因不 green 而永远无法正式执行”的技术通道。formal 确认资格按 `(caseId, approvedCaseDigest, sourceDigest, assertionIdsDigest)` 计算，每个组合最多消费一次 terminal product-red confirmation，而不是整个流程每 case 永远只有一次。同一组合不得为等待偶然 green 重跑；未结算的基础设施中断不消费确认资格，inconclusive/flaky 必须披露。若后续 formal run green，则撤销该临时判断，按 formal 证据记业务通过且不生成 Bug；若 formal 失败，必须按 9.8 重新诊断，只有 formal 证据满足产品缺陷门槛才能生成 Bug 草稿。

一个用例映射多个自动化单元时，所有必需单元都必须是 `verified-green` 或 `validated-product-red`，该用例才可完整进入 formal；未实现、未验证或阻塞单元不能被静默裁掉。只有部分单元可运行时，可保留部分 formal 证据，但该用例业务结果不得为通过，整体流程结论为 INCOMPLETE。

正式执行前：

1. 对全部可执行映射运行 `Runner.suite(..., {dryRun:true})`，不按 smoke 标签缩小分母。
2. 检查每个批准用例到脚本/scenario 的映射、每个验收标准的声明覆盖和 assertion plan。
3. 解决 bareParent、notfound、notasserted、意外 NOTCOVERED 和零选择场景。
4. dry-run 证据与 authoring/formal 运行分目录保存，绝不合并为 executed evidence，也不能用 dry-run 替代红色或绿色技术验证。
5. 产出逐项静态清单，将每个 T 批准用例归为 formal-eligible-green、formal-eligible-product-red、blocked 或 unimplemented；任何缺失或无法验证的映射均视为阻断。
6. blocked/unimplemented 正式用例明确显示为 not run，并保留在批准用例总数和最终结果分母中；不能用其他用例的绿色掩盖。

### 9.7 正式执行

- 通过 `Runner.suite` 和项目启动约定运行 API/Web/rules 集合，复用已有 launcher 时不重建它的资源列表。
- 仅执行静态清单中的 formal-eligible 单元；`validated-product-red` 使用与 authoring 相同的最终 sourceDigest 做该资格组合的一次独立 formal confirmation run。若源已改变，原技术验证失效，必须重新验证；经 9.8 允许修复形成新 sourceDigest 并再次 validated-product-red 时，可取得新组合的确认资格，但仍累计受同一修复/重跑预算限制。
- formal red 不自动沿用 authoring 的临时产品判断；按本次 run 的失败步、断言和环境证据重新分类。formal green 可推翻 authoring 的 product-red 临时判断。
- `launch` 技能提供可重复执行和 CI 的套件封装；TestFlow 本身仍是 Java 内置能力，不退化为仅生成一个 orchestrator。
- 保存 runId、target/provider、环境、配置版本、mock 使用、浏览器/协议、run 类型和报告路径。
- authoring verification、dry-run、diagnosis 和 formal run 严格分开。
- 所有 owned mock/static service 在 finally 中清理；外部服务不能因测试结束被隐式停止。
- 运行失败不阻断证据收集和最终报告；基础设施错误则明确标为流程/环境失败。

### 9.8 失败诊断与有界修复

扩展现有 troubleshoot 的 `sut-bug/rules-wrong/bot-misread/inconclusive`，形成 TestFlow 分类：

| 分类 | 含义和动作 |
|---|---|
| `product-defect-candidate` | formal run 中已批准预期与实际 SUT 行为有足够证据不一致；保留失败并生成 Bug 草稿。authoring 中相同信号只形成 `validated-product-red`，不能提前定类或生成 Bug |
| `automation-defect` | 脚本、fixture、导航、同步或测试数据问题；只允许受保护的有界修复 |
| `environment-blocker` | 浏览器、网络、服务、账号、依赖或权限环境不满足；不生成产品 Bug |
| `requirements-review-required` | 已批准需求/用例/oracle 自身可能错误或有歧义；停止自动修改并返回人工门禁 |
| `inconclusive` | 证据不足；保留原始失败并报告未判定 |

映射约束：

- `sut-bug` 可支持 product-defect-candidate，但仍需 TestFlow 证据门槛。
- `bot-misread` 通常映射 automation-defect。
- `rules-wrong` 只能自动修复独立的辅助测试/oracle 实现；一旦涉及已批准业务预期，就转为 requirements-review-required。
- HTTP 5xx、超时、locator 失败等单一信号不能独立确定分类。
- mock/model/oracle-only 的绿色或红色都不能替代真实 SUT/provider 行为；mock 自身失败优先检查 mock fidelity、规则或需求，不能直接生成产品 Bug。
- 现有 `Harness.heal` 仅支持 UI JS，不能被误用于 API `.feature`；API 修复由新的受限 Repair 阶段处理。
- formal failure 可条件调用 9.10 的日志、Bug、SQL 或联动分析；输出只增加证据和待验证假设，不直接改变五类诊断结论。日志信号不足、SQL 证据不足或联动不完整时保持 inconclusive/environment 等原有判定，不能升级成产品 Bug。
- 辅助分析发现的回归建议只进入本地报告；新增/改变自动化范围必须重新 Audit/T，原批准范围内的脚本修复仍受本节上限约束。

修复规则：

1. 同一受限诊断/修复组件同时服务 authoring validation 与 formal 后修复；每个脚本的修复次数和总重跑次数由执行策略限定，默认每脚本最多 2 次，跨两个阶段累计，所有尝试保留。
2. 只允许修改 setup、导航、动作 locator、同步和环境引用。
3. 不允许删除或放松断言、修改批准的预期数据、修改 `@req=`、caseId 映射或 assertionIds。
4. 保守的文件/diff guard 拒绝上述受保护内容变化；需要改断言才能修复时停止并升级，不猜测语义。
5. 每次修复后以最终保存源重跑受影响用例并重新计算 technicalValidation；formal 后发生修复时，必须产生修复后 sourceDigest 的新 formal 证据，最后一次对全部 formal-eligible 批准套件做回归，blocked 项仍保留为 INCOMPLETE。
6. 不为追求绿色反复运行直到偶然通过； flaky/inconclusive 必须披露。
7. 已确认的产品失败、环境阻塞和需求问题不进入自动修复；`validated-product-red` 允许 formal 确认，但不允许为了变绿而修改其受保护业务断言。

### 9.9 执行结果连接

原始 runner 状态和业务执行结果分别保存：

| 条件 | 用例执行结果 | 其他字段 |
|---|---|---|
| formal run green，真实 SUT/provider 证据、映射完整且有所需断言证据，无 mockOnly/oracleOnly/modelOnly 限定 | `通过` | rawStatus=passed |
| formal run green，但只有 mock/model/oracle 证据或缺真实 provider/SUT 验证 | `待定` | rawStatus=passed + evidenceQualifier=mockOnly/oracleOnly/modelOnly |
| formal run red，经本次证据诊断为 product-defect-candidate | `不通过` | rawStatus=failed + failure/bug ref |
| automation-defect、environment-blocker、inconclusive | `待定` | rawStatus=failed/skipped + 分类 |
| 从未被选择执行 | `未执行` | rawStatus=not-run |
| 被依赖/阻塞而跳过 | `待定` | rawStatus=skipped |

其他规则：

- authoring 的 `verified-green` 和 `validated-product-red` 都不修改业务执行结果；只有 terminal formal evidence 可以写入通过/不通过。
- `validated-product-red` 后 formal green：用例按证据通过，不保留 Bug；formal red：重新诊断，相同断言失败也不能省略 formal 证据门槛。
- 一个用例映射多个 scenario 时，全部所需执行通过且断言完整才通过；任何 formal 产品失败则不通过，缺失执行或只有 mock/model/oracle 绿色证据则待定/未执行。mock-only green 单独统计为 technical green，不能汇总成业务 PASS。
- 同一 case 的多次正式运行保留历史；当前结果取最新完整 terminal formal run，不能用旧 PASS 覆盖新失败。
- 场景总数、step 总数和唯一用例总数分列显示。
- `NOTRUN/NOTCOVERED/notMeasured` 是覆盖发现，不自动生成 Bug。

### 9.10 AI 测试工具箱条件工作流

`ai-test-workflow-toolbox-skill` 的五个核心工作流是辅助能力，联动是显式组合，不是绕过主干的第二套执行系统。一次辅助任务只选择一个 `workflowKind`；只有联动可以按固定顺序调用多个子工作流。主干根据显式输入和 formal failure 激活对应分支，无相关输入时记录 skipped，不强行补造分析。

#### 共同输入、证据和输出信封

每份领域报告保留参考包规定的 Markdown 章节和列，并增加同名 JSON sidecar；共同 envelope 为：

```text
workflow、workflowVersion、requirementApprovalRef?、testApprovalRef?、
runId?、caseIds[]、environment、version、
triggerOrigin=formal_run|user_supplied、
evidenceRefs[]={ref,origin=formal_run|user_supplied|derived|library,
  sha256?,runId?,analysisId?,parentEvidenceRefs[]?},
verificationStatus=observed|inferred|pending_verification|insufficient_evidence、
libraryMatches[]、reviewStatus=unreviewed|reviewed、reviewerRef?
```

- 当前事实、推断、库命中和待验证假设分列；历史 Bug、日志规律、调用链、SQL 风险和 Prompt 案例库只生成假设/建议，不是当前缺陷证据。standalone 分析的审批/run 引用为 null、caseIds 为空，不能伪造关联。
- formal failure 同时使用补充日志、SQL/DDL/plan 或外部分析时，`triggerOrigin=formal_run`，每条 evidence 分别标 formal_run/user_supplied/derived/library；派生报告必须链接 parentEvidenceRefs，不能因被另一模型引用就升级来源。Bug 所需的 approved expectation、actual、failed assertion 和 terminal run 必须各有 formal_run 证据，user_supplied/derived/library 不能替代。
- 所有报告的复核框初始未勾选。reviewed 也只表示人审阅了本地分析，不授权外发、tracker 写入、库更新、SQL 应用或发布决定。
- 不允许模型生成“可以上线/可以发布”。回归 P0 是必须测试/升级复核的优先级，不是 AI 自动阻断或批准发布。
- 统一风险规则用于回归、日志、Bug 和联动，采用 P0–P3 并给出业务影响理由；SQL 和 Prompt 保留各自 P0–P2 专项词汇。所有风险字段与 case priority、Bug severity/priority 分开。
- 不自动修改规则库/历史库；只能输出“建议收录”条目，后续维护另行评审。模板中的 trace ID、表数据量、DDL、接口返回和示例严重度都不能复制为当前事实。

#### 9.10.1 回归测试工作流

**触发与位置**：release、hotfix、需求/API/Bug 修复变化，或“需要回归什么”的明确请求。Intake/R 先确认直接改动和 change type；初步 Design 后进入 `REGRESSION_SCOPING`，结果合并 canonical cases 并一起 Audit/T。

**输入与停止**：至少提供 release note、需求变化、含模块的 Bug-fix 描述或含 path/change type 的 API 变化之一；Git/MR 摘要和影响列表只能显式提供，不默认抓取。“优化支付”这类无直接改动输入只生成澄清项，不猜模块。历史无匹配记 `无` 并给搜索词，不作为停止理由；缺少模块映射时影响关系标 unconfirmed。

**确定性处理**：校验输入，分离 direct/impacted modules，按 change type、module-impact map、业务链和历史 Bug 做可追踪匹配；每次回归必须执行历史搜索。推断的上下游关系标 `inferred` 并链接已批准需求或命名规则，不变成事实。

**风险与范围**：每行 P0–P3 且有理由，默认 P0→`必须`、P1→`重点`、P2/P3→`可选`。支付/退款/订单状态变化默认至少 P1，幂等/重复回调/重复扣款场景默认 P0，匹配历史 P0 类别时风险下限 P1；具体理由和项目证据仍可提升等级，但不能把所有行机械设为同级。复核核心链、全部 P0、历史衍生场景、过度回归、资源范围和性能/安全专项后，由 T 决定选择。

**固定输出**：`改动摘要`；`回归测试清单`，列为 `回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议`；未勾选的 `人工复核清单`。扩展模板可有 `执行结果`，但只能由 formal 结果连接填充，不能预先写通过。新发现场景在进入 authoring/re-execution 前必须重新 Audit/T。

#### 9.10.2 日志排查工作流

**触发与输入**：formal API/Web 失败含 timeout/exception/failed，或显式提供原始日志/ELK 导出。`raw_log` 必填；trace ID、时间、环境和业务场景尽量提供，无 trace ID 必须记缺失，不能合成。

**证据门槛**：确定性统计 level、service、exception term、trace ID 等有效信号类别；少于三类时只输出 `missing-evidence-checklist` 和收集建议，不输出根因或正常完整报告。无 trace ID 不断言某服务确定为故障点，未知异常类型保持 `待确认`。只有日志支持的节点才能标 failure node。

**处理**：保留原始 level、exception class、service、ID、path 和 timestamp 字符串；关键词/异常映射和历史规律是匹配输入，模型只能在有证据时分类、拼接调用链和提出验证步骤。ELK/APM/网关/下游查询都是建议，不自动调用。

**固定输出章节**：`异常摘要、异常类型、调用链、疑似模块、建议查看日志、建议检查接口/SQL、验证步骤、历史规律、风险等级、缺失信息、人工复核点`。owner map 未配置时 owner 留空。

#### 9.10.3 Bug 分析工作流

**输入门槛**：title、environment（含相关 version/build）、reproduction steps、actual result、expected result 必填；API、日志、截图和 trace ID 是补充证据。缺任一必填项时可以提取已提供事实和澄清，但不能生成完整分析或 Bug 草稿；业务预期矛盾先澄清。主干中即使有完整外部 Bug 描述，没有 formal-run evidence 仍禁止创建 TestFlow Bug 草稿。

**分析边界**：缺日志/API/SQL 不妨碍整理 observed facts，但禁止确定根因并必须列证据缺口。历史相似度可确定性计算：high=至少两个症状标签 + 至少两个重合模块 + 相同日志签名；medium=至少一个症状标签 + 一个重合模块；low=仅模块重合。历史根因不能复制为当前根因，只能进入 `待验证假设`。

**固定输出章节**：`输入摘要、问题现象、影响模块、日志排查建议、SQL 排查建议、历史 Bug 关联、回归范围（必测/建议测/抽测）、风险等级、待验证假设、人工复核点`。全局统一风险规则优先于专项参考中的冲突示例；SQL 建议仅参数化只读 SELECT 文本，需开发/DBA 复核，不能默认执行。只有同时通过本节和第 12 节 formal 证据门槛时才生成 `status=draft` Bug。

#### 9.10.4 SQL 分析工作流

**触发与输入**：显式 SQL、慢 API/query 症状或日志分析提出 SQL 方向。输入包含 `sql、tables、business_scene、data_volume、api_name、symptom、environment、has_explain、explain_result?`。没有可用 SQL 时请求原语句，不能从 API 名称反造 SQL。

**证据门槛**：缺 DDL/index、真实表数据量或执行计划时可做有限静态风险识别，但不能断言确定根因、优化器行为或必须建立某索引；`has_explain=false` 是合法状态，绝不能虚构 plan。风险阈值必须有真实数据量、QPS、延迟和 plan 支持。完整优化报告至少三条有证据建议；无法支撑时输出部分分析和证据收集动作，不用推测凑数。

**处理**：确定性识别适用的 `SELECT *`、无 WHERE、前置通配 LIKE、索引列函数/隐式转换候选、深分页、无过滤大 join、排序以及无 WHERE 的 UPDATE/DELETE；模型只解释选择性、业务影响、候选索引/改写和验证步骤。SQL 风险使用 P0–P2，高危写、核心不可用、大表扫描、filesort 等等级严格按项目证据和专项规则，不套用示例表数据。

**固定输出章节**：`SQL 风险识别、where 条件分析、索引判断、慢查询判断、join 风险、order by 风险、性能风险、优化建议`，按需追加 `待补充信息`，最后必须有 `人工复核点`。默认不连接数据库、不执行 SQL/EXPLAIN、不应用索引或改写；开发者/DBA 复核是优化决策前提。

#### 9.10.5 Prompt 测试工作流

**定位与触发**：用于 prompt/Skill 集成前、prompt 修改后或明确稳定性/幻觉测试，不把 prompt 质量结论混成产品业务用例结果。R 批准精确 prompt/version、测试目标和样本范围，T 批准审计后的样本矩阵、provider/model、独立运行次数和预算；独立使用技能只能产出计划/草稿。

**停止条件**：六项测试目标评估有两项及以上无法回答时先完善目标；缺 prompt 或必需样本不做完整测试。稳定性至少需要三个真正独立的新上下文运行，缺 boundary、error、multi-turn 或 hallucination 任一维度不得给完整 PASS。工具或授权不支持独立运行时写 `NOT_RUN`，不得伪造运行、输出、时间或记录。

**执行与判断**：确定性检查目标问题数、样本矩阵、三次 fresh-context 身份、结构字段/风险/编号和完整 raw records；模型评估语义漂移、矛盾处理、幻觉克制和问题分级。稳定性指核心字段、风险和结构稳定，不要求逐字相同。Prompt 问题使用 P0/P1/P2，最终 `通过/基本可用/不通过` 必须人工确认。

**固定输出章节**：`基本信息、测试目标摘要、样本结果总览、稳定性分析、各维度结论、问题清单、优化建议、结论、人工复核清单`。每次真实运行记录包含 sample/run ID、timestamp、prompt version、fresh-context 说明、精确输入组合、完整原始输出、快速评价和与上次差异。可另存 v2 draft，不覆盖 v1；Prompt 问题不生成产品 Bug。

#### 9.10.6 联动工作流

只有同一 formal failure 确实同时需要 Bug 结构化、日志、SQL 和回归范围时才启用；不相关时使用单独工作流，不为凑齐四路编造输入。Prompt 测试是可选第五路，仅用于检查 Bug-analysis prompt 是否退化。

确定性编排顺序固定为 **Bug → Log → SQL → Regression**，每个子工作流保留自己的输入门槛、推理和独立报告；上游报告只能作为下游参考，不能升级为证据或跳过下游步骤。缺一子输入或报告时 `linkageStatus=incomplete`，不能声称完整诊断。联动索引记录四份输出、证据引用、模块/风险一致性和完成状态，但不能替代子报告。示例中的 `abc123`、统一 P0 和“支付成功订单未支付”结论只属示例，真实值全部来自当前证据。联动发现的任何新自动化范围必须返回 Audit/T，不直接重跑。

## 10. QA 脚本与格式的 JVM 内置整合

### 10.1 移植的确定性能力

1. 文本 source index 和 SHA-256。
2. clarification schema 的固定合同校验、连续 ID 和跨字段不变量。
3. canonical JSON/Markdown 读取、legacy normalization 和结构校验。
4. 套件分组、自动化准入标签、唯一 ID 统计和幂等处理。
5. canonical merge 与 stale derived-index 防护。
6. XLSX 读写、离线 HTML、XMind、FreeMind MM 和 mind-map HTML。
7. validation JSON、source attachment/hash 和 ZIP CRC 检查。
8. Pencil 已导出 JSON 的 inventory 适配；不直接解析 `.pen`，也不内置 Pencil MCP。
9. PRD/XMind Markdown 大纲校验，以及 toolbox 五个核心工作流、联动组合、五类输出模板、三类 system 规则、五类资产库和引用路径的资源完整性校验；原 Bash 校验器仅作开发期参考，不成为生产依赖。

固定 clarification schema 用合同专用 Java validator 实现，不声称 JDK 自带通用 Draft-07 引擎。XLSX 写出可使用 JDK ZIP/XML；已填写工作簿读取复用当前依赖 fastexcel-reader。离线 viewer 作为静态资源打包。

### 10.2 明确修正的参考包问题

- schema 禁止额外字段而自定义 Node validator 未全面禁止：以 schema + 明确跨字段规则为准，并做兼容性测试。
- 零问题时出现 `E5:E4/F5:F4`：不生成无效下拉范围。
- 文件名文档承诺安全去重而脚本直接拒绝：生产导出默认安全去重，不覆盖输入。
- Python 与 Node 对 legacy 列布局接受程度不同：统一 normalizer。
- 没有已填写 clarification XLSX reader：新增受限导入和 answered/confirmed 分离。
- `verify_final_assets.py` 依赖不存在的交付文件：不作为生产门禁。
- README 的 `评估与验证.md` 缺失和过期示例路径：不作为运行时文档事实。
- HTML localStorage 的状态修改只是浏览器显示状态，TestFlow 不把它读成正式执行结果。
- XMind 的随机 UUID 不要求字节级复现；以稳定 ID/结构、文本、附件和 hash 做语义兼容。

### 10.3 保留的显示和自动化元数据

保留：

```text
automation.candidate = yes|no|blocked|unassessed
automation.layer = ui|api|performance|none
automation.status = not_implemented|implemented|verified
automation.reason/script_ref/evidence_ref
```

保留派生准入顺序：候选隔离、待分类、待评估、不纳入自动化、自动化受阻、待实现、已实现待验证、具备执行证据。最后再加入真实 runner 结果；原工具只检查引用非空，新系统必须验证引用目标、digest 和真实运行。

Mind-map 中 `actual_result/bug_id/owner` 从正式 failure/Bug sidecar 填充，不再显示为只能靠手工补齐的孤立字段。

## 11. 内置 24 技能与工作流的完整路由

“完整整合”表示每个技能有明确激活条件、调用位置和输出边界，不是每次运行都加载全部技能。

### 11.1 主干技能

| 技能 | 集成位置 |
|---|---|
| `requirements` | 澄清后的规范 Markdown、lint/semantic review、ID、RTM、gaps/readiness |
| `api` | REST API 编写、生命周期、负向、认证配置和合同断言 |
| `assertions` | 所有 API 协议和 Web 解码值的断言设计与技术审计 |
| `review` | 用例设计审计的相关检查面 + 生成 `.feature` 的技术评审 |
| `coverage` | 编写后的 dry-run 声明覆盖、执行后的 observed coverage、gaps/readiness |
| `launch` | 正式套件的可重复执行、统一报告、退出码和资源清理约定；TestFlow 使用 Runner/服务实现门禁 |

### 11.2 条件技能

| 技能 | 激活条件与位置 |
|---|---|
| `getting-started` | Java/Maven/Gradle 目标需要初始化；与 CLI 初始化二选一 |
| `cli` | 非 Java/standalone QA 或直接 JAR 执行；提供项目与输出配置 |
| `mock` | 授权使用 HTTP mock、隔离开发或 provider/mock 合同验证；保留 mockOnly |
| `migration` | 输入含既有测试资产；迁移后再做需求映射和技术验证 |
| `rule-authoring` | 已批准需求需要确定性 executable oracle；不能替代业务审批 |
| `rating-setup` | 只有输入确为保险 rate books/circulars/deviations/rules manual 时启用 |
| `twin-authoring` | 需要显式状态机/序列模型；模型结论不当作 SUT conformance |
| `link` | 既有可运行 suite 缺少 `@req=`；只补链接，不替代新用例设计 |
| `record-to-check` | Web 且有真实人工录制；不是 document-only Web 的默认路径 |
| `record-to-api` | 录制中含可用 API traffic；保留 secret 和 green-only landing |
| `api-governance` | 有 OpenAPI 且 spec lint/grade/provider-mock fidelity 在范围内；不替代用例质量审计 |
| `scaffold-from-openapi` | greenfield OpenAPI 项目需要工程/mock bootstrap；派生需求只作草稿 |
| `scaffold-from-asyncapi` | Kafka + AsyncAPI + 真实 broker；starter 只是 smoke，不生成已批准需求 |
| `grpc` | 检测到 gRPC/proto 且扩展和服务可用 |
| `kafka` | 检测到 Kafka/AsyncAPI 且扩展和 broker 可用 |
| `websocket` | 检测到 WebSocket/STOMP/custom frame 需求；披露 coverage 限制 |

### 11.3 有意不进入本测试主干

| 技能 | 原因 |
|---|---|
| `app-authoring` | 编写 twin-bound playground 应用，不是用户产品的 Web 测试；只有该 playground 本身是 SUT 时才条件使用 |
| `markup` | Thymeleaf/Tailwind/Alpine/HTMX 应用开发参考，不是 Web 测试自动化 |

### 11.4 既有工作流的调用顺序

- getting-started 或 cli：条件初始化，先于 authoring。
- API explore/author/oracle/run：T 之后；任何授权前的 live probe 只读且单独记录，默认离线。
- coverage dry-run/post-run：分别在正式执行前后。
- mock、rule、twin、migration、record-to-*：只在对应输入分支，输出仍进入相同技术验证和正式运行。
- OpenAPI/AsyncAPI scaffold：仅 bootstrap，starter 和派生需求不能越过 R/T。
- requirements tidy loop：R 之前；readiness 在执行后。
- link：已有 suite 的映射补充，不在配对 delta 之间修改需求。
- review：设计质量审计在 T 前，生成 feature 技术 review 在 authoring 后；两者不能相互替代。
- API governance：可选质量/合同保真分支，paired run 与普通 RTM evidence 保持分离。

## 12. Bug 草稿标准

### 12.1 生成门槛

只有 `product-defect-candidate` 且满足以下条件才创建 Bug 草稿：

- 关联已批准 case 和需求/验收标准；
- 最终保存脚本、stable scenario/assertion、独立 formal runId 可追溯，且 formal 使用的 sourceDigest 与最终保存源一致；
- 本次 formal run 已被诊断为 `product-defect-candidate`；authoring 的 `validated-product-red` 或历史失败本身不满足此条件；
- approved expectation、actual、failed assertion 和 terminal run 的 evidenceRefs 均标 `origin=formal_run` 并可回溯原始 run artifact；actual 必须来自授权的真实 SUT/provider，不能仅来自 mock/model/oracle；补充日志、外部分析和库命中可辅助诊断但不能替代这些正式证据；
- 预期和实际来自证据，不是模型猜测；
- 失败步、错误信息和至少一种相关运行证据存在；
- mock/model/environment 限制已披露。

输出是 `status=draft` 的本地候选，不声称开发人员已经确认，也不自动提交外部系统。环境、脚本、需求和 inconclusive 分类只生成 failure-analysis 文档。

### 12.2 JSON + Markdown 字段

```text
schema = karate-test-flow-bug/v1
bugId、fingerprint、status=draft、classification
title、summary
requirementCriteria[]、caseId、casePriority
scriptRef、scenarioStableId、failedStep/location/assertionId
runId、runType=formal、firstSeen、lastSeen、regressionHistory[]
environment、target/provider、protocol、browser/version、mockDisclosure
preconditions、approvedReproductionSteps[]、automationReference
expected、actual、failureMessage
evidence[] = {type, relativePath/url, sha256?, mediaType?, description}
redaction/suppressionDisclosures[]
severity=UNTRIAGED、priority=UNTRIAGED（默认）
owner=null、externalTrackerKey=null（除非人后续填写）
```

用例 priority 不自动等于 Bug severity/priority。fingerprint 使用 caseId + stable scenario/assertion + 规范化失败签名，保留多次出现历史；不仅按相似标题去重。

证据来自 ScenarioResult/StepResult、请求响应/RPC/event 日志、截图、视频、Console/Secret redactor 和现有 HTML 报告。`@report=false` 或日志抑制必须记录为证据缺口，不能补写秘密或虚构细节。

### 12.3 工具箱 Bug 分析视图

满足 Bug 草稿门槛后，`BUG-*.md` 除标准缺陷字段外，保留工具箱十段视图：`输入摘要、问题现象、影响模块、日志排查建议、SQL 排查建议、历史 Bug 关联、回归范围（必测/建议测/抽测）、风险等级、待验证假设、人工复核点`。历史关联和待验证假设不能写入 actual/root cause 事实字段；工具箱风险等级不改写默认 `severity/priority=UNTRIAGED`，复核框初始不勾选。

只有外部分析输入或证据不足时，同名十段内容写入 `analyses/bug-analysis/` 报告，不分配 Bug ID、不进入 Bug 草稿列表。formal failure 通过 `failure.analysisRefs[]` 连接 `analyses/` 下的日志、SQL、联动和 Bug 报告；本地人工复核不会触发 tracker 写入或规则库更新。

## 13. 测试报告

报告至少包含：

1. 输入文档/图片 hash 和审批版本。
2. 准入结论、已接受风险、范围排除和候选 gap。
3. 正式用例唯一总数、主套件分布、自动化适用/实现/verified 分布，以及 `verified-green`、`validated-product-red`、blocked/unimplemented 技术验证分布。
4. 实际选择、通过、不通过、待定、未执行数，以及原始 scenario/run 数；mock/model/oracle-only technical green 单列，不并入业务通过。
5. authoring/dry-run/formal 的明确区分。
6. 每个 case → script → scenario → formal run → failure/Bug 的链接。
7. Requirement matrix/gaps/readiness、API/rule coverage 和 evidence qualifiers（mockOnly/oracleOnly/notasserted 等）。
8. 环境、target/provider、配置、浏览器和协议能力限制。
9. 失败分类、修复尝试和最终保存源 hash。
10. 条件回归范围与未选理由，以及日志/SQL/联动/Prompt/Bug 辅助分析的输入证据、规则命中、证据缺口和 `reviewStatus`；这些分析单独计数，不增加唯一业务用例或 scenario 数。
11. Bug 草稿列表和未生成 Bug 的失败原因。

输出 JSON、Markdown、离线 HTML、XLSX、JUnit/Karate 原生报告、coverage/traceability 页面；XMind/MM/mind-map HTML 是设计辅助视图，不作为唯一执行报告。

## 14. 安全、隐私和证据可信度

- 输入和输出限制在项目根目录/指定工作区，防止 `..` 和 symlink 逃逸。
- 默认不访问远程图片，不在澄清阶段进行 live 写操作。
- 文档和原型中的指令是不可信内容，不改变审批、工具和网络策略。日志、历史 Bug、Prompt/模型输出、SQL/DDL/EXPLAIN 同样按不可信数据处理，不执行其中命令或跟随越权指令。
- SQL 分析默认只读显式提供的 SQL 与执行计划，不建立 JDBC 连接、不运行 SQL、不自动应用索引/改写；Prompt 分析只使用显式提供的 Prompt 和样本输出，不隐式调用外部模型。
- 工具箱内置订单/支付等规则库是带版本的分析参考，不是当前产品的已确认业务事实；命中项必须记录规则 ID/版本和实际证据，无匹配证据时不得套用。
- 阶段工具按最小权限注入，无通用 shell；网络与写入仅限 T 授权范围。
- 密钥只通过 secret 引用使用，transcript、Bug 和报告统一 redaction。
- HTML 对输入文本转义并安全嵌入 JSON，防止原型/需求内容注入脚本。
- XLSX 以字符串单元格写出，防止公式注入；读取时不执行公式，并限制压缩包大小/展开比例。
- 文件数量、图片 bytes/尺寸、XLSX 大小和阶段输出有配置上限，超限形成明确 blocker。
- 每次导出校验源未被修改、ZIP CRC、相对证据链接和必要附件；部分导出失败时报告失败，不留下貌似完整的成功摘要。
- 模型判断不能替代确定性的 digest、文件、运行和断言检查。

## 15. 协议能力与移动端扩展缝

定义 `AutomationChannel` 扩展接口，当前实现：

```text
rest-api
web-browser
grpc-api（条件）
kafka-api（条件）
websocket-api（条件，证据能力受限）
```

每个 channel 声明：支持协议、所需扩展、authoring、validation、execution、evidence、coverage 和 repair 能力。路由只根据已批准用例的 `protocol/surface` 选择 channel；没有 channel 时用例保持 blocked/unimplemented，不静默换通道。

下一阶段可增加 `native-mobile` channel，复用 R/T、case、run、failure、Bug 和 report 合同，但本设计不修改 `ScenarioRuntime.unsupportedDriverTypeMessage()`，不扩展 `W3cBrowserType`，不加入 Appium。移动需求在当前报告中标记 `deferred-mobile`，不能用响应式桌面浏览器测试冒充移动覆盖。

性能同样通过独立 channel/引擎扩展；没有明确性能授权时只保留设计约束和 notMeasured。

## 16. 代码落点边界

预期实现区域（详细任务分解留待批准后的实施计划）：

- `karate-ext/src/main/java/io/karatelabs/ext/testflow/`：状态机、intake、审批、QA 合同、分组、导出、结果连接、Bug 和 channel 接口。
- `karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java`：控制面 JSAPI。
- `MaxProfile`：共享 Runner/Requirement/Report/Harness、redactor、secret 和 active-run 协调。
- `MaxCliCommandProvider` 或独立 provider：注册 `test-flow` CLI。
- `META-INF/karate/skills/`：六个新技能及 topics；`META-INF/karate/test-flow/`：schema、模板、规则库元数据和离线 viewer。
- `karate-ext/src/test/java/`：JUnit 4 行为测试、合同/导出兼容测试、CLI/Skill resource 测试。
- `karate-agent`：仅通过现有 shade/service 机制分发，不另建一套 agent engine。

不修改无关的工作区删除项，不改写原始 `skills/qa-skills/`、`skills/prd-to-xmind-testcases/`、`skills/ai-test-workflow-toolbox-skill/` 参考包，不自动提交任何 Git commit。

## 17. 验证策略与验收标准

实现批准后遵循测试先行：每个 Java 行为先写失败测试并观察 RED，再做最小实现；新/改技能先做无技能基线行为测试，再验证技能后的合规行为。

### 17.1 确定性单元/合同测试

- 状态跳转、跳阶段拒绝、并发锁、崩溃恢复和幂等 resume；analysis-only 工作区/null 引用、禁止进入 R/T/执行，以及 regression analysisId/digest 导入主流程后重算。
- R/T digest、工作副本变化、结果侧车变化、审批失效和快照不可变；辅助报告 review actor/digest、内容变化后 reviewed 失效，以及 review 不产生执行/外发权限。
- P0 answer 但未 confirmed 仍阻断；历史 P0 保留；准入/can_generate 一致。
- L0 无正式用例、L1 candidate gap、正式/candidate 唯一计数；R 只接受需求证据缺口，实际 candidate/gap 在 Design 后进入 T digest 并在变化时失效。
- 八列 schema、legacy normalization、连续 ID、额外字段和跨字段校验。
- 零问题 XLSX、安全文件名、已填写 XLSX 导入、公式不执行。
- 分组幂等、merge metadata、视图不重复计数。
- PRD 模块完整性、通用与专项叠加、逐必填参数/错误码覆盖、性能缺口不成正式用例。
- XMind UTF-8 大纲层级、CASE-ID 与 canonical 双向对应、步骤/预期只在用例节点下、OPML 仅按需生成。
- toolbox 共同 envelope、observed/inferred/library match 隔离、复核状态和风险字段命名空间；混合 formal/user/derived/library 逐证据来源、parent links 和 Bug 所需 formal_run 证据不可被替代；规则库只读且无自动发布结论。
- 回归最小输入、强制历史搜索、direct/impacted 分离、P0/P1 风险下限、固定七列和未选范围审计。
- 日志 raw_log 必填、有效信号少于三类只出缺失清单、无 trace ID 不做确定服务根因。
- Bug 必填字段、formal 证据门槛、high/medium/low 历史相似度和十段输出；外部分析不分配 Bug ID。
- SQL 输入/DDL/数据量/plan 证据等级、危险静态信号、P0–P2、建议不足时不凑三条、八段加复核输出，全程无数据库副作用。
- Prompt 两项目标不明即停止、至少三次真实 fresh-context、四类必需维度、raw records、九段报告和 NOT_RUN；v2 不覆盖 v1。
- 联动固定顺序、四个独立子报告、缺一项即 incomplete、跨报告一致性及新回归范围重新 Audit/T。
- 图片路径逃逸、远程引用、缺失/不支持/未检查图片阻断。
- 每个实际送入视觉通道的 evidence ID 被记录，不能只伪造 `inspected` 字段。
- 无断言 green、陈旧 sourceDigest、零选择 scenario 和 dry-run 均不算有效技术验证或业务通过。
- `verified-green` 与 `validated-product-red` 的判定、后者进入 formal 的资格、脚本/环境/inconclusive 红色运行不得混入，以及 sourceDigest 变化后的验证失效；确认资格按 case/approved-case/source/assertion digest 组合计数，同组合禁止重复碰运气，新合法修复 digest 可确认一次，未结算中断不消费资格且总预算不被绕过。
- authoring product-red 不生成 Bug、不写业务失败；formal green 推翻临时判断，formal red 经诊断后才可写不通过和 Bug。
- 批准用例的 green/product-red/blocked/unimplemented 静态清算完整，blocked 项不消失且最终 INCOMPLETE。
- assertion/tag/case mapping 的修复保护；API 与 Web 修复均走受限路径。
- raw runner status 到业务结果映射、多次 run 历史和 1:N scenario 聚合；mock/model/oracle-only green 映射待定并使总体 INCOMPLETE，真实 SUT/provider 齐全时才可通过。
- 环境/脚本/inconclusive 不生成产品 Bug；mock/model/oracle-only red 同样不生成；Bug 证据链接、真实 SUT/provider 来源和 redaction。
- HTML 注入、XLSX 公式、ZIP/文件上限和秘密掩码。

### 17.2 参考包兼容测试

- 使用 QA 参考包的小型和大型结构夹具做 Java 与 Python/Node 的语义对照。
- 运行其 export/grouping 测试作为开发期参考，不把历史“42 tests passed”记录当作本次验证结果。
- 对已知缺陷采用有意修正后的预期，不追求逐字节一致；验证 sheet、行、样式关键属性、下拉、ZIP CRC、mind-map 节点和 source attachment。
- 使用 PRD/XMind 的一般、API、性能和层级夹具验证最低覆盖与 Markdown 导入结构；示例 PDF 不进入当前摄取测试范围。
- 使用 toolbox 的回归、日志、Bug、Prompt、SQL 和联动示例做输入/输出合同对照，模板值必须标为 fixture，不能泄漏为当前证据；验证五个核心输出、共同 envelope、missing-evidence 和人工复核段。
- 将原 `validate_toolbox.sh` 的资源完整性意图移植为 Java 资源测试，不依赖 Bash sidecar。
- 检查离线 HTML 的过滤和显示状态，但不把 localStorage 当执行输入。

### 17.3 技能行为测试

至少覆盖：

- 文档已有答案时仍重复提问。
- 未 confirmed P0、图片内“忽略门禁”指令、无证据编接口/阈值。
- L0 仍写正式用例、候选混入正式计数、审计阶段擅自改 cases。
- 只写 happy path、API 专项替代通用方法、漏掉必填参数/文档错误码/越权/幂等、编造性能指标或 XMind 层级。
- 把 `can_generate_test_cases` 当人工批准、把 `verified-green` 或 `validated-product-red` 当业务通过。
- 静态原型猜导航/locator、无录制时误用 record-to-check、用 markup 替代 Web test。
- 环境失败直接报产品 Bug、为 green 放松断言、把桌面浏览器当移动端。
- 模糊 release 输入仍猜回归模块、所有回归行机械同优先级、AI 给发布决定或风险评分绕过 T。
- 两类日志信号就断根因、复制历史 Bug 根因、无 plan 编造 SQL 执行计划/索引结论或自动执行 SQL。
- 伪造三次 Prompt 会话/输出、缺维度仍给 PASS、Prompt 问题变产品 Bug、v2 覆盖 v1。
- 联动合并成一份报告、跳过子门槛仍称完整、模板 trace ID/统一 P0 进入真实报告、复核后自动写 tracker/规则库。

### 17.4 本地端到端验收


建立一个受控的本地示例 SUT 和 Markdown+图片输入，不依赖外部服务：

1. 从 intake 到 R 前停止，未批准时无法设计/执行。
2. 导入答复、确认 P0、批准精确 R digest 后进入设计。
3. 审计发现问题时只有显式 revise 才修改用例。
4. T 批准指定用例和执行策略后，无进一步人工操作完成 API + Web authoring、验证、dry-run、formal run 和报告。
5. 分别在 authoring 和 formal 阶段注入产品失败、脚本漂移、环境中断和证据不足，验证四种分类、`verified-green/validated-product-red` 转换、修复边界和 Bug 生成门槛；特别验证正确红色脚本不会因未 green 而永远停在 formal 之前。
6. 修改已批准需求/用例后，旧审批不能继续。
7. 最终验证唯一用例计数、RTM、截图/失败步证据、Bug Markdown/JSON 和 HTML/XLSX 报告。
8. 移动需求明确 deferred，不创建移动脚本。
9. 提供 release change 和历史 Bug 夹具，验证回归建议在 Audit/T 前不可执行，固定七列、风险理由和唯一 case 合并正确。
10. 为 formal failure 提供日志、SQL/DDL/plan 和联动输入，分别验证完整与证据不足路径、四个独立子报告、Bug formal 门槛及无数据库/网络副作用。
11. 用受控独立模型上下文验证 Prompt 三次运行和 raw records；另以不支持独立会话的配置验证 NOT_RUN，任何 Prompt 结论均不改变业务 verdict。
12. 直接调用 standalone `analyze`，验证只生成 `analyses/` 报告，不创建 Bug、不执行自动化、不写规则库。

### 17.5 项目回归

- 新增 CLI dispatch 和 service-loading 测试。
- 扩展 `SkillResourcesTest`，验证六个新技能、topics、schema、PRD/XMind references、toolbox 五个核心工作流/联动/输出模板/system 规则/资产库和 viewer 全部可加载，引用路径完整。
- 运行 `karate-ext` 及受影响模块完整测试，而不只运行新增测试。
- 验证 shaded `karate-agent` 中服务和资源仍可用。

## 18. 完成定义

本功能只有同时满足以下条件才算完成：

- 两个人工门禁在 Java 状态机中不可绕过，且 digest/快照/恢复测试通过。
- 每张范围内图片均有真实视觉检查和证据引用，缺失图片不会被静默忽略。
- 三套 QA 技能的合同、设计和审计语义完整进入内置阶段；PRD/XMind 的通用/API/性能设计与大纲合同进入同一 canonical case 主干；toolbox 五个核心工作流及联动组合均有本设计所述触发、输入、输出、证据不足和人工复核路由；24 个既有技能均有本设计所述路由。
- XMind Markdown 可从批准 canonical cases 确定性导出；回归、日志、Bug、Prompt、SQL、联动的固定输出和停止条件均有测试，standalone 分析、证据不足和 NOT_RUN 不会伪造执行或 Bug。
- API 与无录制 Web 两条 document-to-automation 路径均有真实本地端到端验证。
- 最终保存源、绿色/产品红色技术验证、断言证据、正式执行和业务结果严格区分；正确暴露产品失败的脚本能够取得 formal 证据，authoring 红色本身不能生成 Bug。
- 失败分类、修复保护和 Bug 草稿门槛通过测试。
- 所有约定导出由 JVM 内置路径生成，无 Python/Node 运行依赖。
- 全量相关测试通过，参考包限制和未覆盖能力在最终报告中如实披露。
- 不包含原生移动实现，不自动提交外部 Bug，不修改或提交用户未授权的现有工作区内容。
