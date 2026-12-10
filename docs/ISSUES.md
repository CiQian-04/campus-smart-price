# 问题与缺陷清单

> 对象：campus-smart-price 校园二手智能定价交易系统
> 整理日期：2026-12-10
> 核对方式：**读码 + 真机实测**（后端 jar 已实际启动，MySQL 未启动状态下打了 7 个请求；前端/定价服务为静态核查）

## 分级

| 级别 | 含义 | 处理原则 |
|---|---|---|
| P0 | 算错数、扣错人、流程卡死、核心卖点失效 | 答辩前必须修 |
| P1 | 与《系统规格说明书》明确不符，评委照书对会问 | 按优先级补 |
| P2 | 体验与工程质量，不影响主流程 | 有余力再修 |

---

# 一、P0：会算错、会卡死、会让核心功能失效

## A1 举报成立时扣错人的信用分

- **位置**：`backend/.../admin/AdminController.java:11`
- **现象**：管理员判定举报成立，被扣 15 分的是**举报人**，被举报人毫发无损。
- **根因**：代码取的是 `reporter_id` 去执行扣分：

```java
long reporter = ((Number)rows.get(0).get("reporter_id")).longValue();
db.update("UPDATE t_user SET credit_score=GREATEST(0,credit_score-15) WHERE id=?", reporter);
```

- **影响**：信用体系的反向激励——举报越多自己分越低，直接违反 FR-UC-07 / FR-AD-03。
- **怎么改**：按 `t_report.target_type` 解析出真正的被处罚人再扣分。

```java
var rep = db.queryForMap("SELECT target_type,target_id FROM t_report WHERE id=?", id);
int type = ((Number)rep.get("target_type")).intValue();
long targetId = ((Number)rep.get("target_id")).longValue();
long penalized = switch (type) {
    case 1 -> db.queryForObject("SELECT seller_id FROM t_item WHERE id=?", Long.class, targetId);
    case 2 -> targetId;
    default -> db.queryForObject(
        "SELECT reviewee_id FROM t_review WHERE id=?", Long.class, targetId);
};
```

同时 `status` 要限定只能传 1 或 2，现在是任意 int 都收。

## A2 封禁后旧令牌照样能用

- **位置**：`AuthController.java:9`（登录才查 status）、`:14`（`user()` 不查 status）
- **现象**：管理员封禁用户后，该用户手里的 token 继续访问一切接口。
- **实测**：`user()` 只做 `sessions.get(token)`，全程不碰数据库。
- **影响**：直接违反 FR-AD-02 验收标准「封禁后该用户令牌立即失效」。
- **怎么改**：`user()` 里补一次状态校验（每请求一次主键查询，可接受）：

```java
Long id = sessions.get(auth.substring(7));
if (id == null) throw new ApiException("登录已失效");
Integer st = db.queryForObject("SELECT status FROM t_user WHERE id=?", Integer.class, id);
if (st == null || st != 0) { sessions.values().remove(id); throw new ApiException("账号已被封禁"); }
```

> 注意 `user()` 目前是 `static` 且没有 `JdbcTemplate`，需要改成实例方法，或改成拦截器统一鉴权（推荐，见 C1）。

## A3 下单时面交时间被丢弃

- **位置**：`OrderController.java:7`
- **现象**：`Create` record 收了 `meetTime`，INSERT 语句里根本没有 `meet_time` 列，`t_order.meet_time` 永远是 NULL。
- **实测**：`grep -rn "meet_time" backend/src` 零命中，只有建表语句里有这个字段。
- **影响**：FR-TR-03 要求填写期望时间，订单详情/时间轴拿不到数据。
- **怎么改**：INSERT 补列 `meet_time`，`ps.setObject(8, r.meetTime())`；`meetPlace` 加非空与长度（≤100）校验。

## A4 商品快照手拼 JSON，标题带引号就下单失败

- **位置**：`OrderController.java:7`

```java
String snap = "{\"title\":\"" + String.valueOf(i.get("title")).replace("\"","") + "\",\"price\":" + i.get("price") + "}";
```

- **现象**：标题含 `\`、换行、制表符时生成非法 JSON，`t_order.item_snapshot` 是 JSON 列，MySQL 直接报 3140 → 下单 500。用 `.replace("\"","")` 删引号还会把用户标题改掉。
- **怎么改**：用 `ObjectMapper` 序列化 Map，别手拼：

```java
String snap = new ObjectMapper().writeValueAsString(Map.of(
    "title", i.get("title"), "price", i.get("price"),
    "cover", i.get("cover") == null ? "" : i.get("cover")));
```

## A5 发布商品没有事务，估价失败会留下半成品

- **位置**：`ItemController.java:9`
- **现象**：方法上没有 `@Transactional`。流程是「插商品 → 插图片 → 调估价 → 写 `t_price_quote`」，最后一步 `saveQuote()` 抛异常时，商品和图片已经落库且不回滚。
- **影响**：库里出现没有估价记录的商品，成交时 `t_price_feedback.quote_id` 为空，偏差回流断链（违反 FR-PR-06）。
- **怎么改**：方法加 `@Transactional`。注意估价是外部 HTTP 调用，别把 250ms 网络等待圈进长事务——正确做法是先估价、再在事务里写库。

## A6 重复注册 / 重复评价直接 500

- **位置**：`AuthController.java:8`、`CommunityController.java:4`
- **现象**：`t_user.student_no`、`campus_email`、`t_review(order_id,reviewer_id)` 都是唯一键，撞键抛 `DuplicateKeyException`，`ErrorHandler` 只接 `ApiException`，用户拿到 Spring 默认 500 体。
- **实测**：`curl` 打 `/api/v1/items`（MySQL 未启动）返回

```json
{"timestamp":"...","status":500,"error":"Internal Server Error","path":"/api/v1/items"}
```

  与 `ApiResponse` 的 `{success,data,message}` 完全不是一个形状。
- **怎么改**：`ErrorHandler` 增加 `DuplicateKeyException` 分支，返回 `ApiResponse.error("学号或邮箱已被注册")` / `"该订单你已评价过"`。

## A7 已通过认证的用户重复提交，会被打回待审核

- **位置**：`AuthController.java:11`
- **现象**：提交认证时无条件 `UPDATE t_user SET auth_status=1`。已认证（2）的用户手滑再交一次，状态退回 1，发布权限当场消失。
- **根因**：`t_user_auth` 没有 `UNIQUE(user_id)`，同一用户可以堆多条待审记录；管理员审核两条时，后审的覆盖先审的。
- **怎么改**：
  1. 建表加 `UNIQUE KEY uk_user(user_id)`；
  2. 提交前判断 `auth_status IN (1,2)` 直接拒绝，只有 0/3 可提交；
  3. 审核时用 `WHERE id=? AND status=0` 已做了乐观锁，保留。

## A8 非法估价入参被静默吞掉，负数使用月数反而涨价

- **位置**：`ItemController.java:11`（Java fallback）、`pricing-service/app/main.py:9`
- **实测**：`{"original_price":1000,"condition_lvl":9,"used_months":-5}` → HTTP 200，`p50=566.8`

```json
{"success":true,"data":{"p10":453.44,"p50":566.8,"p90":680.16,"source":"baseline","reasons":[]}}
```

- **根因**：Java fallback 里 `Math.max(1,Math.min(5,level))` 静默夹取成色；`used_months=-5` 让折旧系数 `1-(-5*0.018)=1.09` **大于 1**，越用越值钱。
- **影响**：Python 侧本来有 `Field(ge=1,le=5)` 会返回 422，但 Java 的 `catch(Exception)` 把 422 也当故障降级了，前端完全看不到错误。
- **怎么改**：Java 侧转发前先校验（`condition_lvl` 1-5、`used_months` 0-240、`original_price`>0），非法直接 `ApiException`；折旧系数补 `Math.min(1.0, ...)` 上限。

## A9 缺原价时按 100 元估，不报错

- **位置**：`ItemController.java:11`
- **实测**：`{"category_id":2,"condition_lvl":3}` → `p50=82.0`（因为 `getOrDefault("original_price",100)`）。
- **根因**：`ItemInput` 用原始类型 `double originalPrice`，JSON 缺字段自动补 0；`estimate()` 里 `getOrDefault` 兜到 100。
- **影响**：卖家漏填原价，系统给个 82 块的"权威估价"，比不给还糟。
- **怎么改**：`ItemInput` 改 `Double originalPrice` 并校验非空 >0；`estimate()` 缺原价时走「按品类中位数」分支（spec 6.2 有定义），而不是拍一个 100。

## A10 商品不存在返回 500，不是 404

- **位置**：`ItemController.java:8`
- **现象**：`db.queryForMap` 查不到行抛 `EmptyResultDataAccessException`。
- **实测**：`GET /api/v1/items/1`（MySQL 未启动）→ 500 默认错误体；即使 MySQL 正常，不存在的 id 也是 500。
- **怎么改**：改用 `queryForList` 判空返回 404；顺带补 `detail()` 的 `status` 过滤（现在已下架、已售出的商品照样能通过直链访问，且每次都 `view_count+1`）。

## A11 定价服务读超时 250ms，模型路径几乎必然降级

- **位置**：`config/AppConfig.java:26`

```java
factory.setReadTimeout(Duration.ofMillis(250));
```

- **影响**：spec 要求「估价 300ms 内返回」，但那是服务端处理时间。250ms 的总预算要覆盖建连 + Python 首次请求（还要加载 3 个 LightGBM booster）+ 返回，一旦模型真的训出来接上，这里会常态超时并静默降级到基线——**论文里写的 LightGBM 就永远跑不起来，而界面上看不出来**。
- **怎么改**：超时放宽到 800–1000ms；定价服务启动时预热（加载模型 + 打一次空请求）；降级时把 `source` 和降级原因带回前端，别静默。

---

# 二、P1：与规格书对不上，评委照书对会问

| 编号 | 位置 | 问题 | 规格书要求 |
|---|---|---|---|
| B1 | `pricing-service/app/main.py:9` | 基线用线性折旧 `1-0.018t`，1000 元/12 月/成色 3 → **642.88**；按 spec 6.3 的 `exp(-λt/12)`（数码 λ=0.70）+ 成色系数 0.58 → **288**。**高估 2.2 倍** | 6.3 第一层规则基线 |
| B2 | `ItemController.java:12` | 26 个特征只实现 6 个（category/original/condition/months/accessories 硬编码 2/in_warranty 硬编码 false）；`reasons` 实测返回 `[]`，`similar_items` 永远 `[]` | 6.2 特征体系、FR-PR-02/03 |
| B3 | 全局 | Redis 只写了 `application.yml` 配置，**代码零使用**；无估价缓存（6h）、无模型版本表、无 24h 超时关单定时任务、无限流（20 次/时）、无日志规范 | FR-PR-05/07、FR-TR-05、FR-SE-05、FR-MT-02 |
| B4 | 全部控制器 | 接口路径与 5.2 清单大面积不一致，见下方对照 | 5.2 接口清单 |
| B5 | `OrderController.java:9` | 状态机缺两条规则：①待面交（20）双方都能单方取消，spec 要求需对方同意；②没有 24h 未处理自动关闭 | 2.2 状态机、FR-TR-05 |
| B6 | `frontend/src/App.vue` | 17 个页面只做了 1 个：无注册页、我的商品、商品编辑/下架、商品详情页、消息/会话、管理端 6 个页面全无 | 7.1 页面清单 |
| B7 | `App.vue` 样式 | `@media(max-width:800px){nav{display:none}}`，手机端导航直接消失且无汉堡菜单 → **手机上无法进入"我的订单""智能估价"** | FR-CP-02 375px 适配 |
| B8 | `ItemController.java:8` + 前端 | 详情接口返回了 `cover` 字段但前端不用，商品卡一律 `📦` emoji + 默认底色；详情弹窗只有标题和价格，无图、无描述、无卖家信用 | P03 商品详情 |

**B4 路径对照（左=规格书，右=实现）**

| 规格书 | 实现 |
|---|---|
| `POST /api/v1/price/estimate` | `POST /api/v1/pricing/quote` |
| `POST /api/v1/items/publish` | `POST /api/v1/items` |
| `GET /api/v1/items/mine` | 无 |
| `POST /api/v1/orders/{id}/confirm` | `POST /api/v1/orders/{id}/transition {status:20}` |
| `POST /api/v1/orders/{id}/finish` | 同上 `{status:30}` |
| `POST /api/v1/orders/{id}/cancel` | 同上 `{status:40}` |
| `POST /api/v1/reviews` | `POST /api/v1/orders/{id}/reviews` |
| `GET /api/v1/users/me/credit-logs` | `GET /api/v1/credit/logs` |
| `POST /api/v1/auth/refresh` / `logout` | 无 |

> 建议：以规格书为准改路径（论文已经写死了），或统一改文档。**两边必须一致**，答辩时评委是拿着 5.2 的表格点接口的。

---

# 三、P2：体验与工程质量

| 编号 | 位置 | 问题 | 怎么改 |
|---|---|---|---|
| C1 | `common/ErrorHandler.java` | 只接 `ApiException`。实测坏 JSON / 空请求体 / 数据库异常全部返回 Spring 默认体，格式不统一 | 补 `HttpMessageNotReadableException`(400)、`DuplicateKeyException`(400)、`DataIntegrityViolationException`(400)、`Exception`(500)，统一包成 `ApiResponse.error()` |
| C2 | `infra/mysql/001_schema.sql` | `t_price_feedback` 建了两次（第 8 行、第 12 行） | 删掉一处 |
| C3 | `pricing-service/app/main.py:18` | 每个请求都 `lgb.Booster(model_file=...)` 重新加载模型；`except Exception: pass` 静默吞掉所有错误 | 启动时（`@app.on_event("startup")`）加载到全局；异常至少 `logging.exception` |
| C4 | `pricing-service/train.py` | 随机 `train_test_split`，spec 明确禁止（价格有时效性，会看到"未来"）；无 `sample_weight`、无早停、无 P10≤P50≤P90 单调性后处理 | 改按发布时间切分；补权重与后处理 |
| C5 | `App.vue` 脚本 | `loadAdmin()` 定义了但**从未被调用**（全文件仅出现 1 次=定义处），"管理入口" tab 是一句占位文字 | 要么接上，要么删掉 |
| C6 | `App.vue` 订单表 | 订单列表不区分买卖双方，`status===10` 就显示"确认订单"按钮；买家点了后端拒绝，而 `transition()` 没有 `try/catch` → **点完毫无反应** | 按当前用户角色过滤按钮；`transition` 加错误提示 |
| C7 | `App.vue` 订单表 | `prop="status"` 直接渲染数字，用户看到的是 `10`/`20`/`30` 而不是"待确认/待面交/已完成"；且无"取消订单"按钮 | 加状态映射与取消入口 |
| C8 | `App.vue` 估价面板 | `v-if="tab==='quote'||quoteResult"` → 一旦估过一次价，切到任何 tab 估价面板都常驻 | 改成 `v-if="tab==='quote'"` |
| C9 | `App.vue` 商品卡 | `{{item.category_id}}` 直接显示数字（"2 · 成色 3"），用户看不懂品类 | 用 `cats` 映射成品类名 |
| C10 | `frontend/src/api.js` | 无响应拦截器，token 过期（后端返回 400 "登录已失效"）时页面只会反复报错，不会引导重新登录 | 加 `interceptors.response`，401/特定 message 时清 token 并弹登录 |
| C11 | `App.vue` 发布按钮 | 未登录/未认证也照样可点，点开才发现不行 | 按 FR-UC-03 置灰并提示"需先完成校园认证" |
| C12 | `AuthController.java:5` | `sessions` 是静态 Map，登录只增不减，没有登出接口也没有过期清理 → 长期运行内存只涨 | 加 `logout`；token 存 `(userId, expireAt)`，懒清理过期项 |
| C13 | `ItemController.java:7` | 搜索 `LIKE` 未转义 `%` 和 `_`，搜一个 `%` 就返回全站商品 | 转义后再拼 `%...%` |
| C14 | `AdminController.java:12` | 异常价格预警 `JOIN t_price_quote` 未取最新一条，一个商品改过几次价就出现多行重复；且没有 spec 要求的"一键下架" | 子查询取 `MAX(created_at)` 那条；补 `POST /admin/items/{id}/offline` |
| C15 | `pricing-service/` | 无 venv、依赖一个没装（实测 `import fastapi` 直接 ModuleNotFoundError）；README 写 Python 3.12，本机是 3.13 | 按 README 建 venv；把实际验证过的版本写回 README |
| C16 | 项目根 | **没有 git 仓库**、没有 `.gitignore`、没有后端/定价服务的 Dockerfile（`compose.yaml` 只有 mysql+redis）、`mvn` 不在 PATH（无法重新构建 jar） | `git init` + 补 Dockerfile；或至少在 README 写清构建命令与 Maven 安装方式 |

---

# 四、建议修复顺序

1. **先修 A1–A5**（4 处逻辑错误 + 1 个事务），半天量，全是"答辩现场一点就露"的硬伤。
2. **再修 A6–A11**（错误处理 + 入参校验 + 超时），让系统"出错时说人话"。
3. **B4 路径对齐 + B2 定价依据**：这两条是评委必问的，路径对不上等于接口清单作废；`reasons` 空着等于"智能定价"没有解释性。
4. **B1 基线公式**：必须和论文里的公式统一，否则实测数字和论文对不上，很难解释。
5. 剩下的 B6/B7/B8 页面缺口，按演示流程需要补（至少：注册页、我的商品、管理端审核页）。
6. C 组随时可做，优先 C1、C5、C6、C7（都是用户能直接看见的）。
