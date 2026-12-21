# 核心接口与状态约定

接口统一使用 `/api/v1`。登录后的请求携带 `Authorization: Bearer <accessToken>`。JSON 响应结构为 `{success, data, message, code, traceId}`，成功时 `code=0`，失败时 `data=null`。同一请求的 `X-Trace-Id` 与响应中的 `traceId` 对应。审核图片和商品图片返回二进制数据，失败时仍返回 JSON。

| 功能 | 路径 | 核心参数或结果 |
|---|---|---|
| 注册与登录 | `POST /auth/register`、`POST /auth/login` | 注册接收 JSON，或上传含 `account`、`realName`、`photo` 的 multipart。登录接收学号与密码 |
| 校园认证 | `POST /users/auth-apply`、`GET /admin/verifications`、`POST /admin/verifications/{id}` | 申请使用 multipart，照片仅管理员能从 `GET /admin/verifications/{id}/photo` 查看 |
| 品类与检索 | `GET /categories/tree`、`GET /search/items` | 按父品类检索包括子品类。可传 `q`、`categoryId`、`conditionLevel`、`campus`、`minPrice`、`maxPrice`。排序 `sort` 支持 `latest`（默认）、`priceAsc`、`priceDesc`。从 `page=1` 开始，每页 20 件，筛选后总数见 `X-Total-Count` |
| 我的商品 | `GET /items/mine?page=1` | 只显示本人未删除的商品。可传 `q` 按标题查找、`status` 按状态（0–6）筛选。关键词最多 80 字，每页 12 件，筛选后总数见 `X-Total-Count` |
| 发布 | `POST /items/publish`、`POST /admin/items/{id}/audit` | 发布需校园认证，商品通过审核后可下单。发布、保存草稿和编辑均要求标题去掉首尾空白后为 2–80 个字符。原价为 0.01–99,999,999.99 元，标价为 0.01–99,999 元。图片先提交到 `POST /item-photos`，与外部链接合计最多 6 张 |
| 管理端数据看板 | `GET /admin/dashboard?days=7` | 仅限管理员。可选 7、14、30 天，默认 7 天。返回本期和上期汇总、每日趋势、成交品类、估价来源、平台概况及待办 |
| 后台商品管理 | `GET /admin/items` | 仅限管理员。默认返回在售和已售，可传 `status=1` 或 `3`、`categoryId`、`page`、`size`。按父分类查询包含子分类，总数见 `X-Total-Count` |
| 估价 | `POST /price/estimate` | 必填 `categoryId`、`conditionLevel`，无历史成交统计时还要提供 `originalPrice`。可传 `usedMonths`、`accessories`、`inWarranty`、`brand`、`title`、`description`、`campus`、`hasPhoto`。返回 `quoteId`、`p10`、`p50`、`p90`、`source`、`featureVersion`、`modelVersion`、`factors`、`pricingContext`、`similarItems` |
| 个人资料 | `GET /users/me`、`PUT /users/me/profile` | 仅更新当前账号的 `nickname` 和 `campus`。昵称去掉首尾空白后为 2–12 个字符，常用校区为马尾校区或连江校区，空值取消设置。已有商品不随之更改 |
| 交易概览 | `GET /users/me/overview` | 返回本人在售商品数 `selling`、作为买家或卖家的待确认订单数 `pending` 和待面交订单数 `meeting`、收到的未读消息数 `unread`。查询不会将消息标为已读 |
| 会话 | `POST /conversations`、`GET /conversations` | 提交 `itemId` 创建或复用买家与该商品的会话。列表按最近活动倒序返回，含对方昵称、商品信息、最后一条消息和未读数 |
| 订单会话 | `POST /conversations/orders/{orderId}` | 待确认、待面交或已完成订单的任一方可打开原商品会话。无权访问返回 404，已取消或关闭返回 409。会话列表仅关联同商品、同买卖双方的最新订单，返回订单状态、面交时间地点及取消和仲裁信息。个人通知 `GET /users/me/notices` 的 `chatUnread` 返回未读消息总数 |
| 订单待办 | `GET /orders/mine?todo=true` | 默认关闭，可叠加角色、状态和搜索条件。包含卖家待确认的有效订单、买家待收货的订单、对方提出且待本人回应的取消申请和完成后 7 天内本人尚未评价的订单。仲裁中的待面交订单不计入 |
| 聊天记录 | `GET /conversations/{id}/messages` | 默认取最近 50 条。传 `before` 取指定消息 ID 之前的记录，传 `after` 取之后的记录。两个方向互斥，均不含游标本身。结果按 ID 升序，`sent_epoch` 单位为秒，响应头 `X-Has-More` 表示该方向是否还有记录。仅将本页收到的消息标为已读 |
| 发送消息 | `POST /conversations/{id}/messages` | 提交 `content`，限 1 至 500 字，禁止外链和联系方式。仅会话双方可收发消息，越权返回 403 |
| 面交 | `GET /meet-places?campus=&buyerCampus=` | 返回马尾校区和连江校区各三个推荐地点，优先展示商品所在校区，其次是买家校区。推荐项的 `address` 含校区和地点 |
| 下单 | `POST /orders` | `itemId`、`meetPlace`、`meetTime`，另可提供 `requestId`。新订单的面交时间须晚于当前北京时间。同一买家用相同请求 ID 与相同下单信息重试会得到原订单，修改内容须用新 ID |
| 订单查询 | `GET /orders/mine?page=1&size=12`、`GET /orders/{id}` | 支持用 `q` 搜索商品标题快照或订单号（最多 80 字），用 `itemId` 精确查找关联订单。可同时传 `role`（`all`、`buyer`、`seller`）和 `status`（10、20、30、40、50），筛选后总数见 `X-Total-Count`。详情含双方昵称、评价状态和操作时间轴，仅交易双方能访问 |
| 订单操作 | `POST /orders/{id}/confirm`、`/finish`、`/cancel` | 见状态表 |
| 订单冲突看板 | `GET /admin/order-conflicts?days=7` | 仅限管理员。支持 `days=1`、`7`、`30`。返回范围内冲突次数、原因分布和最近 50 条事件，并单独返回当前状态不一致的总数和至多 50 条明细 |
| 评价 | `POST /reviews` | 订单完成后 7 天内双方各可评价一次，重复评价返回 HTTP 409。逾期缺少的评价由任务补默认好评 |
| 估价审计 | `GET /admin/pricing-quotes/{id}`、`/admin/pricing-quality`、`/admin/ops` | 管理员可查看特征与报价快照、近 30 天质量统计和当前进程的指标 |

`source` 为 `model`、`similar` 或 `baseline`。没有合格模型的品类会返回备用来源和 `fallbackReason`；故障降级另带 `serviceError`。参数错误以 HTTP 400 返回，定价服务协议错误以 502 返回。连接失败、服务超时或上游暂时不可用时，系统可返回 200 和基线报价。公开 API 接收前述字段并转换为 Python 的 `campus-price-v2` 特征契约。Python 会随报价记录实际使用的特征值，普通报价响应省略这些内部值。

同一批行情与模型下，只改变成色时，成色越差，报价区间的各个端点和建议价均不会提高。相似商品估价先统一折算参照商品的成色，再按当前成色计算建议价和区间。`similarItems` 保留商品原始价格。

相似商品估价也会用各参照商品的使用月数进行折算，候选稳定时，目标商品使用时间增长会降低报价。规则基线缺少原价时，以近期成交商品的使用月数中位数为参考。

填写原价时，建议价和区间上限均以原价为上限。模型估价会再按使用时长降低这个上限。估价因该规则被下调时，响应包含 `originalPriceCapApplied: true`。原价缺失时，仍按可用的品类成交数据估价。

非正数成交价或被标记为异常的成交不会成为估价的市场统计样本或相似成交参照。

## 看板统计口径

本期成交中，`simulatedDeals` 为反馈标记为 `synthetic` 的演示订单数量，已包含在 `current.deals` 中。运营看板保留演示交易，估价效果统计排除模拟反馈。非演示定价服务不把本批模拟成交纳入行情，模拟商品也不作为相似推荐的估价参照。

- 按北京时间自然日统计，本期从起始日零点至当前，含今天。上期为紧邻本期之前的同等天数，含完整的最后一天。`updatedAt` 为更新时间的 Unix 秒数。
- `current` 和 `previous` 含成交金额 `amount`、成交笔数 `deals`、新增账号数 `registrations`、估价记录数 `quotes`。`trend` 按日期升序返回 `date`、`values`、`previousDate`、`previous`，无记录日期补零。
- 成交只统计已完成的订单，按 `finished_at` 归日，缺少成交时间的历史订单使用 `updated_at`。品类排行 `categories` 按本期实际成交金额降序排列。估价来源 `sources` 统计本期保存的全部报价，包括发布和编辑。模型使用情况反映历史报价来源，不代表当前模型是否启用。
- 当前在售 `onSale` 排除封禁卖家的商品。今日成交 `dealsToday`、用户总数 `users`、已认证数 `verified`、累计订单状态分布 `orderStates`、待审核与待处理数量 `pendingAuth`、`pendingItems`、`pendingReports` 以及当前订单商品不一致数 `anomalies` 均独立于筛选周期。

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

## 交易仲裁、个人服务与通知

待面交订单超过约定时间 24 小时，或取消申请 24 小时无人回应，系统会转入仲裁。通过 `ORDER_REVIEW_HOURS` 设置小时数，最小为 1。待确认订单仍使用原有的 `ORDER_TIMEOUT_HOURS`。仲裁期间保持商品预订，暂停确认收货及取消操作。恢复交易后清除原取消申请，仍逾期的订单在宽限期后会再次转入仲裁。

| 方法和路径 | 约定 |
|---|---|
| `POST /orders/{id}/appeal` | 交易一方提供 1 至 300 字的 `reason`，每笔待面交订单最多一项未结申请 |
| `GET /orders/cases` | 管理员查看最近 100 项，未决优先 |
| `POST /orders/{id}/resolve` | 非交易当事人的管理员提交 `caseId`、`cancel` 和 1 至 300 字的 `remark`。取消时同步释放商品，恢复时维持预订。重复处理返回 409 |
| `GET /users/me/notices` | 可传 `before`，返回最近 30 条通知及未读总数。面交前 30 分钟内提醒双方，取消申请或仲裁期间暂停提醒 |
| `POST /users/me/notices/read?id=...&all=false` | 标记指定通知已读，传 `all=true` 时处理该 ID 及之前的本人通知 |
| `PUT /users/me/password` | 使用 `current` 验证原密码，`replacement` 至少 8 位、最多 72 字节，修改后所有会话失效 |
| `GET /users/me/quotes` | 本人最近 50 次估价摘要。新估价的 `categoryDeals30d` 和 `demoMarket` 分别表示近 30 天同品类成交数和是否采用演示行情 |
| `GET /price/quotes/{id}` | 仅本人可读取历史报价，其他人请求返回 404。带入对比时仅复制估价表单参数。再次点击获取估价才会生成新记录 |
| `POST /users/me/saved/{id}` | 不传参数记录访问，传 `favorite=true/false` 收藏或取消收藏 |
| `GET /users/me/saved?favorites=true` | 最近 100 件收藏商品，传 false 查看足迹。新收藏保存 `saved_price`，旧收藏可能为空。商品改价审核期间显示上次公开价格。使用 `DELETE /users/me/visits` 清空足迹并保留收藏 |

审核通过后的公开售价低于前一次公开售价时，向仍在收藏的用户发送 `target=favorites` 通知。成交后通知买卖双方以外的收藏者。取消收藏会移除价格记录，重新收藏时按当时售价重新开始跟踪。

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

## 规格书补充接口

除 WebSocket 外均以 `/api/v1` 为前缀。管理接口使用管理员令牌。

| 方法及路径 | 行为 |
| --- | --- |
| GET /auth/email-policy | 查询 required 和 domain |
| POST /auth/email-code | 提交 email，开启邮箱验证时在注册 account 中携带 emailCode |
| POST /users/me/avatar | multipart 字段 photo，最大 2 MiB，限 JPEG、PNG |
| GET /users/{id}/public、GET /users/{id}/avatar | 公开资料及头像，不返回联系方式 |
| PUT /users/me/profile | 原有资料中可选 contact，最长 80 字 |
| GET /search/items | days 支持 1、7、30，q 支持空格分隔多词 |
| GET /items/{id}/changes | 仅商品所有者可读取改价历史 |
| POST /items/batch-offline | 正文为 1 至 12 个商品编号的 JSON 数组，事务内全部成功或全部回滚 |
| GET /admin/manage/{kind} | categories、places、words、logs、orders，后两类支持 q 与 page，每页 30 条 |
| POST /admin/manage/{kind} | 前三类可写，name 必填，按类型提交 parent、sort 或 campus。附 id 更新，附 id 和 remove=true 删除 |
| POST /orders/{id}/resolve | 取消时可传 responsibleId 判定买方或卖方违约，扣 10 分 |
| WS /ws/chat | 首帧含 token，收到 ready 后发送含 key、id、content 的 JSON，id 为会话编号。收到 refresh 后按原 HTTP 游标拉取消息。key 仅关联回执，不用于去重 |
