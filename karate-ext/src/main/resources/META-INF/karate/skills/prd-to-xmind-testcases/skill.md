---
name: prd-to-xmind-testcases
description: "Use in the same Design stage as requirement-test-workbench to organize the same canonical cases into a PRD/XMind-importable Markdown outline and to apply the general, API and performance test-case standards."
---

# PRD/XMind 测试用例设计补充

本技能与 `requirement-test-workbench` 在**同一个 Design 阶段、同一份 canonical cases** 上协同，不串行生成第二套用例。输入只能来自已验证的 R 批准快照及其证据投影；**不扫描 requirements 目录、不自动选择样例、不摄取通用 PDF/DOCX**，也不实现 Pencil/.pen 读取。需要解析的只有外部明确提供并由批准快照覆盖的 Markdown 派生需求。

## 1. PRD 模块提取

1. 先完整提取批准范围内的全部功能/模块，保持产品术语，不遗漏、不改写。
2. 按模块/功能组分解场景；根节点使用 `[产品/项目名] 测试用例`。
3. 测试类型由明确范围和文档内容决定，不能只因为“要 XMind”就猜测接口或性能专项。
4. 模块、测试点和 canonical case 的 `testPointIds` 必须双向可追踪；候选与正式分开。

## 2. 设计规范加载

通用方法始终适用。明确涉及接口或性能时加载对应补充规范，专项与通用**叠加**：

- 未指定专项：使用 [general-testcases-standard.md](references/general-testcases-standard.md)。
- 明确要求接口测试：加载 [api-testcases-standard.md](references/api-testcases-standard.md)，同时保留通用正向/反向/边界/场景/状态方法。
- 明确要求性能测试：加载 [performance-testcases-standard.md](references/performance-testcases-standard.md)，同时保留功能与接口用例；性能设计不授权执行压测。

## 3. XMind Markdown 大纲

采用可导入 XMind 的规范形式，消除“L2 是用例”与“用例必须在 `####`”的层级冲突：

```text
# 产品测试用例
## 需求模块
### 功能/测试组
#### CASE-ID｜单一 scenario 标题
- 步骤：...
- 预期：...
```

- 只使用 `#` 到 `####` 和 `-`/`*` 表达层级；heading 后一个空格。
- 步骤/预期列表只位于 `####` 用例下；不用有序列表、tab 文本或改扩展名冒充导入文件。
- 一个 `####` 节点只承载一个 case，保留 case ID 与追踪关系；不得在一个节点塞入多条例外路径。
- 输出 UTF-8 Markdown，并说明 XMind `文件 → 导入 → Markdown`；OPML 仅在用户明确请求时生成。
- canonical sidecar 中的需求映射、优先级、automation 和执行结果不会因大纲导出丢失。

## 4. 输出边界

- 大纲只是同一 canonical cases 的视图，不新增、不重排、不合并业务用例，不改变正式/候选集合。
- 未知规则、错误码、阈值或导航目标保持 candidate/gap，不因需要画导图而补齐。
- 不在技能内执行任意脚本、shell、网络、数据库或 Pencil/.pen 解析；Java 校验与导出由内置实现完成。
