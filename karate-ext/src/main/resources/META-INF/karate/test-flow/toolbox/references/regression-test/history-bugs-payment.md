> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# 支付域历史 Bug（脱敏示例）

| ID | 现象 | 模块 | 关键词 |
|----|------|------|--------|
| BUG-101 | 支付成功订单未支付 | 订单状态/回调 | 回调、状态不同步 |
| BUG-102 | 重复扣款 | 支付回调 | 幂等、重复回调 |
| BUG-103 | 库存回滚失败 | 库存 | 回滚、取消 |
| BUG-104 | 优惠券已核销订单取消 | 优惠券 | 核销、返还 |
| BUG-105 | MQ 重复消费 | MQ | 重复消费、积压 |
| BUG-106 | 支付流水与订单金额不一致 | 支付流水 | 流水、对账 |
| BUG-107 | 退款成功后订单仍可支付 | 退款/支付入口 | 退款、入口 |

## CSV 格式（可选导入）

```csv
ID,现象,模块,关键词
BUG-101,支付成功订单未支付,订单状态/回调,"回调,状态不同步"
BUG-102,重复扣款,支付回调,"幂等,重复回调"
BUG-103,库存回滚失败,库存,"回滚,取消"
BUG-104,优惠券已核销订单取消,优惠券,"核销,返还"
BUG-105,MQ重复消费,MQ,"重复消费,积压"
```

## 步骤 4 匹配规则

- 按「直接改动模块」「影响模块」过滤上表
- 用改动说明中的关键词（如「回调」「状态」）二次匹配
- 命中项纳入「重点回归」并写入清单「关联历史 Bug」列
