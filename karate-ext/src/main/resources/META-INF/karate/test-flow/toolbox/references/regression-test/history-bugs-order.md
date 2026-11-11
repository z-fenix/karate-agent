> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# 订单域历史 Bug（脱敏示例 · 课堂练习用）

| ID | 现象 | 模块 | 关键词 |
|----|------|------|--------|
| BUG-201 | 取消后库存未释放 | 库存/订单取消 | 取消、库存、释放 |
| BUG-202 | 取消后仍可支付 | 支付入口/订单取消 | 取消、支付、入口 |
| BUG-203 | 取消后优惠券未返还 | 优惠券/订单取消 | 取消、优惠券、返还 |
| BUG-204 | 重复取消报错不友好 | 订单取消 | 重复取消、幂等 |
| BUG-205 | 支付中与取消并发导致双状态 | 订单状态/支付 | 并发、取消、支付中 |

## 步骤 4 产出示例（订单取消场景）

```
重点回归：取消后仍可支付、取消后库存释放、优惠券返还、重复取消幂等、支付中取消并发
```
