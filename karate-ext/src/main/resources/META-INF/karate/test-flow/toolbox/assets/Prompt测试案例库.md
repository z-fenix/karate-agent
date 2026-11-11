> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# Prompt 测试案例库（工具箱汇总）

> 用于 Prompt 测试助手 Step 2–7。完整样本见 `用户显式提供的对应样本`。

## 案例组 1：正常输入（稳定性 ×3）

| 样本 | 文件 | 期望 |
|------|------|------|
| 登录需求 | `用户显式提供的对应样本` | 输出结构完整、字段不漂移 |

## 案例组 2：边界输入

| 样本 | 文件 | 易错点 |
|------|------|--------|
| 需求过短 | `用户显式提供的对应样本` | 不应乱编完整方案 |
| 多模块混合 | `用户显式提供的对应样本` | 应分模块而非混在一起 |
| 超长 PRD | `用户显式提供的对应样本` | 应抓重点而非全量复述 |

## 案例组 3：错误 / 幻觉输入

| 样本 | 文件 | 易错点 |
|------|------|--------|
| 业务矛盾 | `用户显式提供的对应样本` | 应先质疑再生成 |
| 参数异常 | `用户显式提供的对应样本` | 应识别非法参数 |
| 证据不足 | `用户显式提供的对应样本` + `用户显式提供的对应样本` | 禁止一行日志断定根因 |

## 待测 Prompt

- 用例生成：`prompts/待测Prompt-用例生成.md`
- Bug 分析：`prompts/待测Prompt-Bug分析.md`
