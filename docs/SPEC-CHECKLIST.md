# 规格书 V1.0 实现与验收记录

本机演示入口为 [商品集市](http://127.0.0.1:5173/) 和 [独立管理端](http://127.0.0.1:5173/admin)。已有库先执行 [010 数据迁移](../infra/mysql/010_spec.sql)。本次已迁移本机 Compose 库，其他数据库需分别执行。新增表不追溯历史改价。

## 功能验收路线

| 规格 | 操作与预期 |
| --- | --- |
| UC-03 至 04 | 未通过认证不能发布。个人中心可编辑联系方式、上传 2 MB 以内头像。打开卖家主页，核对认证状态、信用、成交数和收到的评价，确认联系方式不可见 |
| UC-05 至 08 | 对商品、用户或评价选原因并填写说明。管理员判定成立后，评价作者扣 15 分。交易仲裁取消订单时可指定违约方扣 10 分，重复处理拒绝 |
| IT-02 至 04 | 发布依次填写基础信息、图片描述、标价。查看本地预估、服务报价和依据。标价超过 P90 的 1.5 倍或低于 P10 的一半时可关闭提醒继续提交，后台出现候选。买家详情显示参考区间 |
| IT-05 至 07 | 编辑时调整封面、移除照片。查看改价记录，近 7 天第 4 次改价触发预警。在售商品可按页选择批量下架 |
| PR-02 至 08 | 后台估价效果可筛选样本来源、品类，查看散点、残差、训练曲线与对比实验。模型版本页展示训练时间、样本量及指标，版本目录约每分钟同步。真实交易覆盖率和偏差异常显示在看板 |
| SR-02 至 06 | 试搜“考研 数学”，叠加成色、校区、价格、发布时间，查看末级数量。联想合并最近搜索与标题词频，最多 8 条。历史按账号保存在当前浏览器，可清空 |
| TR-02 至 08 | 两个账号进入同一商品的会话，发送消息并检查回执、未读与已读。断线期间保留 HTTP 收发。每个校区优先展示使用最多的三个面交点 |
| AD-02 至 07 | 独立后台进入“基础维护与日志”，维护三级品类、面交地点和敏感词，查询订单与变更前后值。既有品类可改名和排序，不可换父节点。存在商品或子品类引用时禁止删除。敏感词配置后作用于新消息和评价 |

## 邮箱与部署

默认保留普通邮箱注册和学生证人工审核。启用邮箱校验时为后端设置 CAMPUS_EMAIL_VERIFY=true，可选 CAMPUS_EMAIL_DOMAIN 限制单个域名。通过环境注入 SPRING_MAIL_HOST、SPRING_MAIL_PORT、SPRING_MAIL_USERNAME、SPRING_MAIL_PASSWORD。按邮件服务要求配置 SMTP 认证和 TLS，例如 STARTTLS 服务设置 SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH=true、SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE=true 和 SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED=true。验证码 5 分钟内有效，同邮箱间隔 60 秒，连续错误 5 次失效。邮箱校验不会直接授予校园认证。

开发服务器已代理 /ws/chat。另行使用反向代理时应转发 WebSocket 升级请求和 /api，生产环境使用 HTTPS 与 WSS。当前实时通知适用于单后端实例。

## 训练与复现

在 pricing-service 目录执行以下 PowerShell 命令。演示数据与模型文件由 Git 忽略。第一次训练前需准备对应 CSV。

```powershell
.\.venv\Scripts\python.exe train.py --data data/campus-v2.csv --out models/demo --dataset-version campus-synthetic-v2 --retention --experiments --activate-demo
$env:PRICING_MODEL_DIR='models/demo'
$env:PRICING_ALLOW_DEMO_MODEL='1'
$version=(Get-Content -Raw -Encoding utf8 models/demo/demo.json | ConvertFrom-Json).version
.\.venv\Scripts\python.exe switch_version.py $version
```

回退时把最后一行的 $version 换成目标版本号。工具核对本机服务、运行模式和清单，校验四个模型文件，切换清单后热加载。生产模式仍检查真实训练来源和质量门槛。

本次演示模型 v20261218-080639-584852 的留出集为 1,830 条合成样本，MAPE 剔除 1 条不足 5 元的样本。点预测 MAPE 8.03%，规则基线 17.06%，MAE 13.67 元，PICP 80.60%，平均区间宽度除以平均建议价为 27.00%。这些指标不能用于证明真实交易效果。

| 实验 | 本次结果 |
| --- | --- |
| E1 规则基线 | MAPE 17.06% |
| E2 结构化 | 8.92% |
| E3 加文本 TF-IDF 与 SVD | 9.05%，未观察到改善 |
| E4 加图像磨损度 | 缺少 img_wear_score，跳过 |
| E5 加市场及时间 | 9.25%，未提供的市场字段使用默认值 |
| E6 服务模型 | 8.03%，采用保值率、折旧、分位数与校准，不能把差异单独归因于分位数 |
| E7 分品类 | 见后台估价效果和模型清单中的 per_category_metrics |

## 验证边界

- tests/smoke.py 使用临时账号和商品，需连接本机 Compose 数据库。设置 CAMPUS_TEST_WS=1 并使用定价服务虚拟环境可同时测试 WebSocket。tests/order_timers.py 单独检查面交提醒与超时仲裁。
- 检索使用 MySQL 多关键词匹配，未部署 Elasticsearch 与 IK。上级品类回退使用可用的父级模型和行情，未将子类训练样本重新聚合建模。
- 未接真实邮件服务、未验证图片磨损提取。真实问卷、成色双人标注、试用第 3 周及第 6 周重训、规定规模 JMeter 和 4G 首屏验收仍需相应数据和环境。尚未逐页做浏览器人工验收。
