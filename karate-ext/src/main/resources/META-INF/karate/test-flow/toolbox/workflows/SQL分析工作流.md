> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# SQL 分析工作流

> 工具箱路径：`ai-test-workflow-toolbox-skill/workflows/SQL分析工作流.md`
> 执行前加载：`system/AI测试工作台总规则.md`、`assets/SQL风险库.md`

## 适用场景

- 用户提供待分析 SQL（可脱敏）
- 接口慢、慢查询、日志排查定位到 SQL 后继续分析

## 必须引用

| 文件 | 用途 |
|------|------|
| `references/sql-analysis/sql_input_contract.yaml` | 输入契约 |
| `references/sql-analysis/sql_risk_signals.md` | Step 1 **必须** |
| 用户显式提供的 DDL | 索引/join；内置 DDL 只为 fixture，不能加载为当前事实 |
| 用户显式提供的数据量 | 扫描行数；内置数据量只为 fixture |
| `references/sql-analysis/risk_levels.md` | P0–P2 |
| `references/sql-analysis/sql_incident_patterns.md` | 历史事故 |
| `assets/SQL风险库.md` | **必须加载** |
| `outputs/SQL分析输出格式.md` | 输出模板 |

## 必填输入

见 `templates/sql_input.yaml` 或 `references/sql-analysis/sql_input_contract.yaml`。

## 执行步骤（8 步，禁止跳步）

| 步骤 | 名称 |
|------|------|
| 1 | SQL 风险识别（对照高危信号） |
| 2 | WHERE 条件分析 |
| 3 | 索引判断（建议验证，不写死） |
| 4 | 慢查询判断 |
| 5 | JOIN 风险 |
| 6 | ORDER BY 风险 |
| 7 | 性能风险输出（P0/P1/P2） |
| 8 | 优化建议（≥3 条，含 explain 验证） |

## 输出

必须符合 `outputs/SQL分析输出格式.md`（8 节与 8 步一一对应）。

## 案例

- 样例 SQL：`用户显式提供的对应样本` 等 5 个
- 完整报告：`用户显式提供的对应样本`
- EXPLAIN 样例：`用户显式提供的对应样本`

## 禁止

- 无表结构/explain 时猜测根因
- 一见慢就说「必须加索引 xxx」
