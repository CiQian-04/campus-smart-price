# 校园二手交易平台 · 智能估价与校内面交

**一把原价 259 元、用了半年的机械键盘，挂多少钱合适？**

卖家填入原价、使用时长和成色，就能看到建议价、参考区间、折旧曲线和相似商品。卖家可以拖动滑块调整标价，买家也能看到这件商品的标价与参考区间相差多少。

这是一个面向高校学生的**全栈毕业设计**，包含学生端、独立管理端和机器学习估价服务。平台支持从发布闲置到预约面交、确认收货和互评的完整流程，款项由双方线下结算。

[功能验收清单](docs/SPEC-CHECKLIST.md) · [模型评估结果](#估价效果如何) · [核心代码](#技术与实现) · [本地运行](#本地运行)

## 谁会使用这个平台

| 角色 | 可以完成的任务 |
| --- | --- |
| 卖家 | 完成校园认证，上传照片，查看估价报告，自主定价，跟踪改价历史 |
| 买家 | 按校区、品类和预算筛选，查看个性化推荐，收藏并接收降价提醒，实时聊天约定面交 |
| 管理员 | 在独立后台审核身份和商品，处理举报与交易纠纷，查看异常价格、成交趋势和模型误差，导出报表 |

## 项目解决了哪些难题

**同一件商品，两个人同时下单怎么办？**

系统在创建订单前锁定商品并检查在售状态，只有一位买家能预订成功。遇到网络超时，买家重复提交同一请求会得到原订单，避免重复下单。

**冷门商品缺少历史数据，卖家还能发布吗？**

系统可参考上级品类的模型和相似商品。数据不足或估价服务暂时不可用时，页面会标明参考价来源，卖家仍可自行定价并提交审核。

**成交后，怎么判断之前的报价准不准？**

订单完成时，系统将成交价与当时的估价关联。管理员可以按品类查看误差，识别持续高估或低估的情况。模拟成交与真实交易分开统计。

## 估价效果如何

在 **1,830 条合成测试样本**上，LightGBM 模型将平均绝对百分比误差从规则估价的 **17.06% 降至 8.03%**。

| 指标 | 演示模型结果 | 如何理解 |
| --- | ---: | --- |
| 平均绝对误差 | 13.67 元 | 预测价与模拟成交价平均相差约 14 元 |
| 参考区间覆盖率 | 80.60% | 约八成模拟成交价落在系统给出的区间内 |

样本覆盖教材、数码、生活用品、运动户外和家具，按时间划分训练、验证、校准和测试集。百分比误差剔除了 1 条低于 5 元的样本。以上结果用于验证算法方案，真实市场表现仍需实际成交数据检验。[查看实验方法和结果](docs/SPEC-CHECKLIST.md#训练与复现)

## 技术与实现

| 模块 | 技术 | 代表性代码 |
| --- | --- | --- |
| 学生端与管理端 | Vue 3、Element Plus、Vite | [估价报告](frontend/src/PriceReport.vue) · [个性化推荐](frontend/src/Recommendations.vue) · [模型分析](frontend/src/ModelEvaluation.vue) |
| 交易服务 | Java 17、Spring Boot、MySQL、Redis、WebSocket | [并发下单与交易仲裁](backend/src/main/java/edu/fit/trade/trade/OrderController.java) · [实时聊天](backend/src/main/java/edu/fit/trade/trade/ChatSocket.java) |
| 估价服务 | Python、FastAPI、LightGBM | [模型训练](pricing-service/train.py) · [在线预测](pricing-service/app/main.py) · [版本切换](pricing-service/switch_version.py) |

[业务回归测试](tests/smoke.py)覆盖注册认证、商品发布、聊天、并发下单、成交反馈和评价。[定时任务测试](tests/order_timers.py)验证面交提醒和超时仲裁。更多细节见[自测记录](docs/SELF-TEST.md)和[接口文档](docs/API.md)。

## 本地运行

首次运行建议准备 JDK 17、Maven 3.9、Node.js 20、Python 3.12 和 Docker Desktop。下方地址仅在本机启动后可用。

### Windows 一键启动

在项目根目录打开 PowerShell，运行：

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\start-dev.ps1
```

按提示选择 Docker Compose MySQL 或已初始化的小皮 MySQL。脚本会启动 Redis、定价服务、Spring Boot 后端和 Vite 前端，并分别打开服务窗口；首次运行会准备 Python 虚拟环境和前端依赖。访问 `http://localhost:5173/` 使用普通页面，访问 `http://localhost:5173/admin` 使用独立管理端。关闭各服务窗口即可停止对应服务；Docker 启动的数据库和 Redis 可用 `docker compose stop` 停止。

小皮 MySQL 需提前启动，且已创建并初始化 `campus_trade` 数据库。脚本会在当前终端安全提示数据库密码，并仅传递给本机后端进程。Docker 模式使用项目默认的本地开发账号。该脚本用于本地开发和演示，不用于生产部署。

后端启动会查找 `PATH` 或 `MAVEN_HOME` 中的 Maven。没有 Maven 时，脚本会用 Java 启动已有的 `backend/target/campus-trade-1.0.0.jar`。如果修改过后端源码，请重新构建 JAR 以使用最新代码。

<details>
<summary>手动启动、数据库迁移与端口配置</summary>

### Windows 手动启动

使用 JDK 17、Maven 3.9、Node.js 20、Python 3.12 和 Docker Desktop。定价服务与训练已在 Python 3.12 上运行验证。

1. 启动 Docker Desktop，在项目根目录执行 `docker compose up -d --wait mysql redis`。新数据库会自动执行初始化和迁移。如果 3306 或 6379 被其他程序占用，在启动 Compose 前设置 `$env:MYSQL_PORT='13306'`、`$env:REDIS_PORT='16379'`。以新端口启动本机 Java 时，设置 `$env:DB_URL='jdbc:mysql://127.0.0.1:13306/campus_trade?serverTimezone=Asia/Shanghai'` 并保留 `REDIS_PORT`。
2. 已有数据库时，从项目根目录执行本次迁移。迁移可以重复执行，会保留认证历史，并把重复待审申请中较早的记录标为已拒绝。

   ```powershell
   Get-Content -Raw -Encoding utf8 infra/mysql/002_issue_fixes.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/003_student_card_and_categories.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/004_retest_fixes.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/005_trade_and_pricing_integrity.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/006_meet_places.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/007_order_conflicts.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/008_services.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/009_favorite_prices.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   Get-Content -Raw -Encoding utf8 infra/mysql/010_spec.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   ```

   已有数据库请先备份，再按编号补齐缺少的脚本。008 创建仲裁、通知和收藏等表，009 为收藏增加价格记录。010 增加改价、异常标价、敏感词及个人资料表。已执行 009 的数据库只需补齐 010，然后启动新后端。详见[规格书验收清单](docs/SPEC-CHECKLIST.md)。旧收藏的收藏时价格留空，在售和预订商品的当前价格用于后续降价判断。

3. 在 `pricing-service` 目录创建虚拟环境并启动定价服务。

   ```powershell
   py -3.12 -m venv .venv
   .\.venv\Scripts\python.exe -m pip install -r requirements.txt
   .\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8001
   ```

   若 Python 3.12 由 uv 或 IDE 管理，使用其 3.12 可执行文件完整路径执行 `-m venv .venv`。

4. 从项目根目录构建并启动后端。PowerShell 找不到 `mvn` 时，用 `& '实际目录\bin\mvn.cmd'` 替换命令开头。已有 JAR 可以直接执行第二行。

   ```powershell
   mvn -f backend/pom.xml -DskipTests package
   java -jar .\backend\target\campus-trade-1.0.0.jar
   ```

5. 在 `frontend` 执行 `npm ci` 和 `npm run dev`，打开终端显示的地址。Vite 默认代理到 8080，使用其他端口时设置 `VITE_API_TARGET`。

也可以用 `docker compose --profile app up -d --build` 启动数据库、Redis、后端和定价服务，再单独启动前端。旧数据库仍需先执行第 2 步。

</details>

### 本地回归测试

启动本地 Compose MySQL、Redis、定价服务、后端和前端后，在项目根目录用 Python 运行 `python tests/smoke.py`。脚本只依赖 Python 标准库和 Docker Compose，会清理本次创建的临时业务数据。测试范围、本次结果和后续优化见 [自测记录](docs/SELF-TEST.md)。

## 演示流程

1. 注册三个账号，分别作为管理员、卖家和买家。首次在本机演示时，在 MySQL 把对应管理员的角色改为 1。

   ```sql
   UPDATE t_user SET role=1 WHERE student_no='管理员学号';
   ```

2. 注册支持校园邮箱和通用邮箱，校园身份审核以学生证为依据。卖家可在注册时勾选「同时申请校园认证」，也可登录后在个人中心提交照片。管理员从 `/admin` 进入独立后台。登录后在「认证审核」查看学生证并通过或驳回。
3. 填写商品信息，可先查看估价，并上传最多 6 张商品照片。商品提交后进入待审核，由管理员在「商品审核」上架。
4. 买家可选马尾或连江校区的学生服务中心、快递站或食堂正门，也可自行填写地址。卖家确认订单，买家确认收货。订单完成后 7 天内双方可评价，逾期由系统记为默认好评。成交价和估价区间写入 `t_price_feedback`。
5. 待确认订单可直接取消。待面交订单需由另一方接受取消请求。超过 24 小时未确认的订单会自动关闭，商品恢复在售。

## 模型训练

在 `pricing-service` 下执行 `.\.venv\Scripts\python.exe train.py --data data/deals.csv`。CSV 必填列为 `published_at`、`deal_price`、`category_id` 和 `condition_lvl`，其余特征可按实际采集情况提供。`sample_source` 支持 `real`、`survey`、`synthetic`，使用历史市场特征时应填写商品发布时已知的统计量。

模型按时间切分训练、验证、区间校准和测试数据。正式训练请在 `sample_source` 中标注真实成交为 `real`。重启 Python 服务或调用本机 `POST /reload` 加载输出。缺少真实训练来源的模型默认不启用，估价页面会显示相似商品或规则基线。

如果 8001 端口已有定价服务运行，请先停止该服务，避免重复启动。新克隆的项目可运行以下命令生成合成数据并训练演示模型。演示模型存放在独立目录，估价页面会标明数据来源。真实成交样本仍需另行评估。

```powershell
.\.venv\Scripts\python.exe demo_data.py
.\.venv\Scripts\python.exe train.py --data data/campus-v2.csv --dataset-version campus-synthetic-v2 --retention --experiments --out models/demo --activate-demo
$env:PRICING_MODEL_DIR='models/demo'
$env:PRICING_ALLOW_DEMO_MODEL='1'
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8001
```

演示模型单独保存在 `pricing-service/models/demo`。若希望本地 `start-dev.ps1` 下次继续启用它，在 `pricing-service` 下运行 `New-Item -ItemType File models/demo/.enabled -Force`。显式设置 `PRICING_ALLOW_DEMO_MODEL=0` 可禁用演示。保值率模型按每百元原价预测未使用时的价值，再按品类、月数折旧。未提供原价或没有对应品类样本时使用原有备用估价逻辑。

### 可选的本地集市演示数据

仅用于本项目独立的 Docker Compose 开发库。先确认 MySQL、Redis 正常且 `http://127.0.0.1:8001/health` 返回 `demoModel=true`，再在另一个终端的 `pricing-service` 目录运行以下命令。

```powershell
.\.venv\Scripts\python.exe -m pip install bcrypt
.\.venv\Scripts\python.exe seed_market.py
```

导入脚本新增 4 个普通演示账号、20 件在售和 60 件已售商品，包含本地 AI 示意图、模拟订单、状态日志、估价记录和反馈。账号名为 `campusdemo20` 至 `campusdemo23`，前两位为卖家。可在首次运行前通过环境变量 `CAMPUS_DEMO_PASSWORD` 指定本地演示密码，否则使用随机密码。账号已存在时不重复导入。看板单列本期模拟成交数，估价效果报表排除这些反馈。离线训练使用独立生成的 CSV，不从看板反复抽取模型自己的报价。

同一学号和 IP 在一分钟内允许 10 次失败登录。独立估价接口每位用户每小时最多调用 20 次。

生产激活、线上监控和备份恢复见 [运维说明](docs/OPERATIONS.md)。接口路径、状态和错误码见 [核心接口约定](docs/API.md)。
