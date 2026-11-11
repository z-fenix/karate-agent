> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# 历史 Bug 库（工具箱汇总）

> **必须加载**。详细条目见 `references/bug-analysis/history-bugs.md` 与 `references/regression-test/history-bugs-*.md`。

## 支付 / 订单类（≥3 条）

| ID | 现象 | 根因 | 模块 |
|----|------|------|------|
| BUG-2024-088 | 支付成功、订单未更新 | MQ 消费失败，订单状态未更新 | 支付、订单、MQ |
| BUG-2023-041 | 支付回调重复 | 幂等校验未拦住 | 支付、订单 |
| BUG-2024-055 | 接口超时 | 连接池耗尽 + 慢 SQL | 网关、订单、DB |

## 其他高频

| ID | 现象 | 根因 | 模块 |
|----|------|------|------|
| BUG-2024-012 | 库存超卖 | 库存扣减未加分布式锁 | 库存、订单 |
| BUG-2023-156 | Token 失效 | Token 刷新机制异常 | 登录、鉴权 |

## 匹配规则

- **高相似**：现象标签 ≥2 + 模块 ≥2 + 日志特征匹配
- **中相似**：现象标签 ≥1 + 模块 ≥1
- **低相似**：仅模块重叠

完整条目与日志特征见 `references/bug-analysis/history-bugs.md`。
