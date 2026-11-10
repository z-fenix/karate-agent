# XMind 大纲导入契约（内置）

本文件是 `prd-to-xmind-testcases` 的内置引用，规定如何把同一份 canonical cases 导出为 XMind 桌面版可导入的 Markdown 大纲，以及可选的 OPML、`.xmind`、FreeMind `.mm` 和离线 `mindmap.html` 视图。所有视图只消费 canonical cases，不新增、删除、合并或重排业务用例。

## 1. 层级：root/module/group/case/detail

规范层级固定为 `root/module/group/case/detail`，消除参考包中“L2 是用例”与“用例必须在 `####`”的文本冲突：

| outlineLevel | Markdown | 含义 |
|---|---|---|
| root | `# [产品/项目名] 测试用例` | 中心主题 |
| module | `## 需求模块` | 与需求模块一一对应 |
| group | `### 功能/测试组` | 模块下的功能或测试组 |
| case | `#### CASE-ID｜单一 scenario 标题` | 一个节点只承载一个用例 |
| detail | `- 标签：值` | 步骤、预期、追踪和候选缺口 |

canonical case 的 `module` 使用确定性、无损的路径语法，场景文本仍来自 case `title`：

- 1 段 `模块`：默认产品根 `产品`，模块为该段，按 `caseType` 分组（功能、API、性能、UI、未分类）。
- 2 段 `模块/功能组`：默认产品根 `产品`，第二段为功能/测试组。
- 3 段及以上 `产品/模块/其余功能组`：第一段为产品根，第二段为模块，第三段及其后的全部段用 `/` 保留为功能/测试组，不得截断或丢弃。
- 不同显式产品前缀（包括显式产品与默认根混用）必须在渲染或写出前失败关闭，不能把用例静默归到错误产品。

## 2. Markdown 导入格式（主产物）

`design/xmind-outline.md` 是 XMind 桌面版 `文件 → 导入 → Markdown` 的主产物。

```text
# Shop 测试用例
## 订单
### 创建订单
#### TC-001｜创建成功
- 用例集：正式
- 优先级：P1
- 前置条件：已登录且拥有订单编辑权限
- 步骤：1. 打开创建订单页面 2. 输入有效订单数据 3. 提交
- 预期：1. 返回可观察的订单创建成功结果 2. 订单可在列表中查询
```

格式规则：

1. 文件必须为 **UTF-8**。
2. 只使用 `#` 到 `####` 表示标题层级；不得出现 `#####` 或更深标题，不用 `.txt` 加 Tab、扩展名替换或纯文本粘贴冒充导入文件。
3. `#`、`##`、`###`、`####` 与标题之间恰好一个空格。
4. 步骤、预期和追踪只以 `-` 列表项出现在 `####` 用例节点下；不得使用有序列表 `1.`、`2.` 表示层级，不得使用 tab 文本。
5. 一个 `####` 节点只承载一个 case，不得把多个异常路径塞进同一节点。
6. 所有文本字段规范化为单行：换行、tab 和其他控制字符不得在导出的 heading 或 bullet 中制造新层级。
7. 保留 case ID、优先级、执行结果、完整 `metadata.automation` 评估（`candidate`、`layer`、`status`、`reason`、`script_ref`、`evidence_ref`），以及存在时的 `requirementCriteria`、`testPointIds`、`sourceCitations` 和 `changeIds`；不得因导出丢失可追踪关系，也不得推断或改写自动化资格。
8. 相同标题或相同 case ID 的多个 canonical 记录不得被合并、去重或静默折叠；导出保持每个输入记录可见，并由稳定节点路径避免输出节点 ID 冲突。

## 3. 正式与候选用例

- `- 用例集：正式` 只用于已批准的 formal case。
- `- 用例集：候选（未批准）` 用于 candidate case，并在其 detail 中保留非空 `- 缺口：...`。
- 候选用例不得被静默呈现为已批准正式用例；正式/候选唯一计数在导出前后保持不变。
- analysis 行和 divider 行不是用例，不生成 `####` 节点，也不参与任何计数。

## 4. 其他导出视图与发布语义

- **OPML** 仅在用户或控制面明确请求时生成 `design/xmind-outline.opml`；默认不写。OPML 与 Markdown 使用同一层级并正确转义 XML 属性。
- `design/mindmap.xmind` 是确定性 ZIP，包含且仅包含 CRC 正确的 `content.json`、`metadata.json` 和 `manifest.json`；manifest 的 `file-entries` 精确列出这三个条目。节点 ID 由稳定路径派生，不要求随机 UUID 逐次相等。
- `design/mindmap.mm` 是格式良好的 FreeMind XML，节点文本必须转义。
- `design/mindmap.html` 是自包含离线视图：不加载远程脚本、样式、图片或其他资源，不执行用例文本中的 markup/script；所有不可信用例文本必须转义。
- 所有视图从同一份 canonical cases 派生。一次请求的全部产物在任何发布前完成渲染和大小预检；多产物发布作为一个整体回滚：后续产物预检或写入失败时，删除本次新建文件、恢复显式目标此前的字节/存在性、清理临时文件，并保留原始异常。失败时不得返回部分成功的 `ArtifactRef` 或留下貌似完整的成功摘要。
- **目录目标**使用安全的非覆盖去重名（`-1`、`-2` 等）；既有文件不被改写。
- **显式文件目标**（`.md`、`.xmind`、`.mm`、`.html`）保留有意的原子替换；显式 Markdown 请求 OPML 时，OPML 写入同目录同主文件名 `.opml`，若该文件已存在则按目录规则安全去重而不是覆盖。显式目标为符号链接时拒绝写入。任何后续发布失败都会恢复显式目标此前的内容或删除本次新建文件。

## 5. 导入步骤

1. 生成并保存 `design/xmind-outline.md`。
2. 打开 XMind 桌面版，选择 `文件 → 导入 → Markdown`。
3. 选择该 `.md` 文件并确认导入。

OPML 只作为明确请求时的备选格式；不得把 Markdown 重命名为 OPML，也不得把任何导出视图当成唯一执行报告。
