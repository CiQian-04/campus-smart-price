# 核心接口与状态约定

接口统一使用 `/api/v1`。登录后的请求携带 `Authorization: Bearer <accessToken>`。JSON 响应结构为 `{success, data, message, code, traceId}`，成功时 `code=0`，失败时 `data=null`。同一请求的 `X-Trace-Id` 与响应中的 `traceId` 对应。审核图片和商品图片返回二进制数据，失败时仍返回 JSON。

| 功能 | 路径 | 核心参数或结果 |
|---|---|---|
| 注册与登录 | `POST /auth/register`、`POST /auth/login` | 注册接收 JSON，或上传含 `account`、`realName`、`photo` 的 multipart。登录接收学号与密码 |
| 校园认证 | `POST /users/auth-apply`、`GET /admin/verifications`、`POST /admin/verifications/{id}` | 申请使用 multipart，照片仅管理员能从 `GET /admin/verifications/{id}/photo` 查看 |
| 品类与检索 | `GET /categories/tree`、`GET /search/items` | 按父品类检索包括子品类。可传 `q`、`categoryId`、`conditionLevel`、`campus`、`minPrice`、`maxPrice`。排序 `sort` 支持 `latest`（默认）、`priceAsc`、`priceDesc`。从 `page=1` 开始，每页 20 件，筛选后总数见 `X-Total-Count` |
| 我的商品 | `GET /items/mine?page=1` | 只显示本人未删除的商品，每页 12 件，总数见 `X-Total-Count` |
| 发布 | `POST /items/publish`、`POST /admin/items/{id}/audit` | 发布需校园认证，商品通过审核后可下单。图片先提交到 `POST /item-photos`，再把返回的地址纳入商品图片 |
| 后台商品管理 | `GET /admin/items` | 仅限管理员。默认返回在售和已售，可传 `status=1` 或 `3`、`categoryId`、`page`、`size`。按父分类查询包含子分类，总数见 `X-Total-Count` |
| 估价 | `POST /price/estimate` | 必填 `categoryId`、`conditionLevel`，无历史成交统计时还要提供 `originalPrice`。可传 `usedMonths`、`accessories`、`inWarranty`、`brand`、`title`、`description`、`campus`、`hasPhoto`。返回 `quoteId`、`p10`、`p50`、`p90`、`source`、`featureVersion`、`modelVersion`、`factors`、`pricingContext`、`similarItems` |
| 面交 | `GET /meet-places?campus=&buyerCampus=` | 返回马尾校区和连江校区各三个推荐地点，优先展示商品所在校区，其次是买家校区。推荐项的 `address` 含校区和地点 |
| 下单 | `POST /orders` | `itemId`、`meetPlace`、`meetTime`，另可提供 `requestId`。新订单的面交时间须晚于当前北京时间。同一买家用相同请求 ID 与相同下单信息重试会得到原订单，修改内容须用新 ID |
| 订单查询 | `GET /orders/mine?page=1&size=12`、`GET /orders/{id}` | 可同时传 `role`（`all`、`buyer`、`seller`）和 `status`（10、20、30、40、50），筛选后总数见 `X-Total-Count`。详情含双方昵称、评价状态和操作时间轴，仅交易双方能访问 |
| 订单操作 | `POST /orders/{id}/confirm`、`/finish`、`/cancel` | 见状态表 |
| 订单冲突看板 | `GET /admin/order-conflicts?days=7` | 仅限管理员。支持 `days=1`、`7`、`30`。返回范围内冲突次数、原因分布和最近 50 条事件，并单独返回当前状态不一致的总数和至多 50 条明细 |
| 评价 | `POST /reviews` | 订单完成后 7 天内双方各可评价一次，重复评价返回 HTTP 409。逾期缺少的评价由任务补默认好评 |
| 估价审计 | `GET /admin/pricing-quotes/{id}`、`/admin/pricing-quality`、`/admin/ops` | 管理员可查看特征与报价快照、近 30 天质量统计和当前进程的指标 |

`source` 为 `model`、`similar` 或 `baseline`。没有合格模型的品类会返回备用来源和 `fallbackReason`；故障降级另带 `serviceError`。参数错误以 HTTP 400 返回，定价服务协议错误以 502 返回。连接失败、服务超时或上游暂时不可用时，系统可返回 200 和基线报价。公开 API 接收前述字段并转换为 Python 的 `campus-price-v2` 特征契约。Python 会随报价记录实际使用的特征值，普通报价响应省略这些内部值。

同一批行情与模型下，只改变成色时，成色越差，报价区间的各个端点和建议价均不会提高。相似商品估价先统一折算参照商品的成色，再按当前成色计算建议价和区间。`similarItems` 保留商品原始价格。

相似商品估价也会用各参照商品的使用月数进行折算，候选稳定时，目标商品使用时间增长会降低报价。规则基线缺少原价时，以近期成交商品的使用月数中位数为参考。

填写原价时，建议价和区间上限均以原价为上限。模型估价会再按使用时长降低这个上限。估价因该规则被下调时，响应包含 `originalPriceCapApplied: true`。原价缺失时，仍按可用的品类成交数据估价。

非正数成交价或被标记为异常的成交不会成为估价的市场统计样本或相似成交参照。

## 订单状态

| 当前状态 | 操作人 | 后续状态 |
|---|---|---|
| 在售商品 | 买家下单 | 订单待确认，商品变为已预订 |
| 待确认（10） | 卖家确认 | 待面交（20） |
| 待确认（10） | 任一方取消 | 已取消（40），商品恢复在售 |
| 待确认（10） | 系统超时任务 | 已关闭（50），商品恢复在售 |
| 待面交（20） | 任一方申请取消 | 仍待面交，记录申请人 |
| 待面交（20） | 对方用 `{ "accept": true }` 同意取消 | 已取消（40），商品恢复在售 |
| 待面交（20） | 对方用 `{ "accept": false }` 拒绝取消 | 仍待面交，清除申请并记入日志 |
| 待面交（20）且没有未决取消 | 买家确认收货 | 已完成（30），商品售出并写入唯一反馈 |

数据库保证每件商品最多有一笔有效订单。订单与商品状态改变、状态事件、成交信用和反馈在同一个事务中写入。完成或取消的重复调用由同样的授权规则处理，不重复生成日志和反馈。

## 错误码

错误编号沿用规格书对应的业务含义，对应的 HTTP 状态以当前 API 为准。部分规格书示例用 HTTP 200 承载业务错误，这里把错误状态交给 HTTP 表达，前端用 `message` 显示原因。

| HTTP | code | 场景 |
|---|---|---|
| 400 | 10001、40003、50003 | 参数不合法、估价字段不合规、不能购买自己的商品 |
| 401 | 10002、20003 | 未登录、令牌失效、账号停用 |
| 403 | 10003、50004、60001 | 越权、无权访问订单、需要管理员权限 |
| 404 | 10007 | 请求的资源不存在 |
| 405 / 406 | 10009 / 10010 | 方法或响应格式不支持 |
| 409 | 10008、20001、50001、50002 | 重复记录或注册、商品已被预订、订单状态冲突 |
| 413 / 415 | 10005 | 上传太大或请求格式不支持 |
| 429 | 10004 | 登录或估价限流 |
| 500 / 502 / 503 | 10006 | 内部服务异常、协议错误、依赖未就绪 |
