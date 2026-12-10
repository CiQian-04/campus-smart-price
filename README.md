# 校园二手智能定价交易系统

## Windows 本地启动

使用 JDK 17、Maven 3.9、Node.js 20、Python 3.12 和 Docker Desktop。定价服务与训练已在 Python 3.12 上运行验证。

1. 启动 Docker Desktop，在项目根目录执行 `docker compose up -d --wait mysql redis`。新数据库会自动执行初始化和迁移。如果 3306 或 6379 被其他程序占用，在启动 Compose 前设置 `$env:MYSQL_PORT='13306'`、`$env:REDIS_PORT='16379'`。以新端口启动本机 Java 时，设置 `$env:DB_URL='jdbc:mysql://127.0.0.1:13306/campus_trade?serverTimezone=Asia/Shanghai'` 并保留 `REDIS_PORT`。
2. 已有数据库时，从项目根目录执行本次迁移。迁移可以重复执行，会保留认证历史，并把重复待审申请中较早的记录标为已拒绝。

   ```powershell
   Get-Content -Raw -Encoding utf8 infra/mysql/002_issue_fixes.sql |
     docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot -proot_dev campus_trade
   ```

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

## 演示流程

1. 注册三个账号，分别作为管理员、卖家和买家。首次在本机演示时，在 MySQL 把对应管理员的角色改为 1。

   ```sql
   UPDATE t_user SET role=1 WHERE student_no='管理员学号';
   ```

2. 卖家登录后进入「个人中心」提交校园认证，由管理员在「后台管理 → 认证审核」通过。卖家返回「我的商品」刷新认证状态并发布。
3. 填写商品信息，可先查看估价。商品提交后进入待审核，由管理员在「商品审核」上架。
4. 买家在集市找到商品、联系卖家或填写面交地点和时间下单。卖家确认订单，买家确认收货。订单完成后，双方可评价，系统将成交价和估价区间写入 `t_price_feedback`。
5. 待确认订单可直接取消。待面交订单需由另一方接受取消请求。超过 24 小时未确认的订单会自动关闭，商品恢复在售。

## 模型训练

在 `pricing-service` 下执行 `.\.venv\Scripts\python.exe train.py --data data/deals.csv`。CSV 必填列为 `published_at`、`deal_price`、`category_id` 和 `condition_lvl`，其余特征可按实际采集情况提供。`sample_source` 支持 `real`、`survey`、`synthetic`，使用历史市场特征时应填写商品发布时已知的统计量。

模型按时间切分训练、验证和测试数据。输出写入 `models`。重启 Python 服务加载模型，也可从本机访问 `POST /reload`。没有模型时使用相似商品或规则基线，界面会显示估价来源。合成数据可验证调用链，模型精度需使用真实脱敏成交样本评估。
