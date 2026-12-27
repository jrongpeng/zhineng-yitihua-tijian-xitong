# 健康管理系统（hms）· 体检中心全流程系统

院内本地化部署的体检中心健康管理系统，支持多机构 + 同机构多院区。覆盖**检前问诊 → 现场登记 → 科室体检（检中）→ 结果采集 → 阳性分级 → 预总检/总检/总审 → 报告发放 → 复检与随访**全流程，并含打印中心（导检单/条码单/结算单）、单位团体业务、统计看板。

- 后端：Spring Boot 3.2.5 / JDK 17 / Maven 多模块 / MyBatis-Plus / MySQL 8 + Redis
- 前端：Vue 3 + Element Plus + Vite（独立工程 `D:\DownLoad\hms-frontend\hms-admin-web`）
- 本 README 反映 **2026-12-24** 的本机实际运行状态（端口已拆分，详见第 2 节）

### 代码仓库

| 仓库 | 内容 |
|---|---|
| [zhineng-yitihua-tijian-xitong](https://github.com/jrongpeng/zhineng-yitihua-tijian-xitong) | 后端（本仓库）：Spring Boot 多模块、SQL 脚本、接口文档、设计稿 |
| [hms-frontend](https://github.com/jrongpeng/hms-frontend) | 前端工程：`hms-admin-web`（管理端 5173）、`hms-enterprise-web`（单位端）、`hms-kiosk`（自助机）、`hms-miniapp`（小程序） |

---

## 1. 快速上手

| 项目 | 地址 / 值 | 说明 |
|---|---|---|
| 前端（本机当前实例） | http://localhost:5173 | Vite dev，代理 `/admin`、`/api`、`/open`、`/jmreport`、`/drag` 到 8079 |
| 前端（默认脚本端口） | http://localhost:5172 | `npm run dev` 默认端口 |
| 后端 | http://localhost:8079 | `hms-admin-api` |
| 登录账号 | `admin` / `123456` | 首次登录后请在右上角姓名菜单改密 |
| 接口文档 | http://localhost:8079/swagger-ui/index.html | SpringDoc OpenAPI 3 |

只需要跑起来时，按第 4 节四步启动即可。

---

## 2. 端口与数据库分工（重要）

同一台机器上并存两套体检系统，**MySQL 端口已按库拆分，不要再混用**：

| 组件 | 端口 | 库 / 账号 | 归属 |
|---|---|---|---|
| mysql8 实例 | **3306** | `hms` 库，账号 `hms`（口令本地自定，不入库） | **本系统（hms）专用** |
| MySQL57 实例 | **3307** | `tj` 库，账号 `root`（口令见本地配置） | medicare 体检系统专用 |
| Redis | 6379 | 无密码，db 0 | 本系统（Session / JWT 黑名单 / 限流） |
| RabbitMQ | 5672 | guest / guest | 可选，未启动只刷 WARN，不影响业务 |
| 后端 admin-api | 8079 | — | 本系统 |
| 前端 Vite | 5173（或 5172） | — | 本系统 |

两套 MySQL 的落地细节：

| 实例 | 程序目录 | 配置文件 | 数据目录 | 启动方式 |
|---|---|---|---|---|
| mysql8（3306） | `D:\Program\mysql8` | `D:\Program\mysql8\my.ini` | `D:\Program\mysql8\data` | 当前为**用户态进程**，非 Windows 服务；重启机器后需手工拉起 |
| MySQL57（3307） | `D:\Program Files\MySQL5\MySQL Server 5.7` | `D:\ProgramData\MySQL5\MySQL Server 5.7\my.ini` | `D:\ProgramData\MySQL5\MySQL Server 5.7\Data` | Windows 服务 `MySQL57`（自动），启停需管理员权限 |

> 2026-12-24 变更：MySQL57 从 3306 改到 3307，medicare 侧配置与启停脚本已同步改到 3307，3306 只留给 mysql8 的 `hms` 库。改动前的备份文件均以 `.bak-20261224` 结尾。

---

## 3. 工程结构

```
hms-parent
├── hms-common          统一返回体、异常、枚举、分页、脱敏、雪花ID、校验注解        （47 个类）
├── hms-dao             表实体 + Mapper + 关键多表 XML                            （114）
├── hms-security        JWT、权限注解切面、数据权限拦截器、登录服务                  （20）
├── hms-service         状态机、登记、叫号、结果解析、阳性分级、知识库、打印、报告    （57）
├── hms-admin-api       院内 Web 后台接口（8079），43 个 Controller                （73）
├── hms-miniapp-api     小程序接口（8081）
├── hms-enterprise-api  企业端接口（8082）
├── sql/                建表与增量升级脚本（幂等，多数启动时自动执行）
├── docs/               方案稿、版式图、接口说明、归档文档
├── scripts/            辅助脚本
├── _run/               本机启动包装：start-8079.cmd（跑打包好的 jar，日志 api-8079g.log）
├── _verify/            自动化验收脚本（CDP / 接口冒烟）
└── _design/、qa-results/、design/   设计与测试过程产物
```

前端工程：`D:\DownLoad\hms-frontend\hms-admin-web`（`src/views` 下 12 个业务分组、75 个页面组件）。

---

## 4. 启动步骤（本机 Windows）

### 4.1 数据库（mysql8 :3306）

```powershell
# 已运行则跳过；当前是用户态进程，不是服务
D:\Program\mysql8\bin\mysqld.exe --defaults-file=D:\Program\mysql8\my.ini --console

# 校验（应返回 hms 库表数；口令用环境变量 HMS_DB_PASSWORD 提供）
python -c "import os,pymysql;c=pymysql.connect(host='127.0.0.1',port=3306,user='hms',password=os.environ['HMS_DB_PASSWORD'],database='hms');cur=c.cursor();cur.execute('select count(*) from information_schema.tables where table_schema=%s',('hms',));print(cur.fetchone()[0])"
```

### 4.2 Redis（:6379）

```powershell
D:\Program\Redis\redis-server.exe
```

### 4.3 后端（:8079）

```powershell
# 方式一：_run 下已打包好的 jar（本机日常用这个）
D:\DownLoad\hms-parent\_run\start-8079.cmd
# 日志：D:\DownLoad\hms-parent\_run\api-8079g.log，看到 "Tomcat started on port 8079" 即就绪

# 方式二：源码打包后运行
mvn -DskipTests package
D:\Program\jdk17\bin\java.exe -jar hms-admin-api\target\hms-admin-api-1.0.0.jar --server.port=8079
```

### 4.4 前端（:5172 / :5173）

```powershell
cd D:\DownLoad\hms-frontend\hms-admin-web
npm install          # 首次
npm run dev          # 5172
# 想换端口：npx vite --host 0.0.0.0 --port 5173 --strictPort
```

### 4.5 冒烟检查

1. 打开 http://localhost:5173 → 登录 `admin/123456`
2. 现场登记页 `http://localhost:5173/onsite-register` 能加载、能按证件号带出历史档案
3. 后端直接访问受保护接口应返回未登录提示（JWT 过滤器生效即正常）

---

## 5. 数据库与脚本

- 主库：`hms`（216 张表，utf8mb4 / InnoDB，无外键，逻辑删除 `is_deleted`）
- 基础建表：`sql/schema.sql`，基础数据：`sql/data.sql`，管理员初始化：`sql/admin-init.sql`
- 增量升级：`sql/*-upgrade.sql` 各功能一份，均为**幂等脚本**；其中一批放在 `hms-admin-api/src/main/resources` 下，由启动引导类自动执行，因此升级不需要手工跑 SQL
- 主要增量脚本：`onsite-register-upgrade`（现场登记）、`v2-upgrade`/`v4-upgrade`/`v5-upgrade`（后台 v2）、`md-upgrade`（主数据）、`medicare-upgrade`（打印/样本/单位业务）、`reexam-flow-upgrade`（复检）、`group-report-upgrade`（团体报告）、`positive-rule-upgrade`（阳性规则）、`check-sheet-upgrade`（检查单）
- 大批量字典/项目导入：`sql/catalog-import.sql`（体检项目目录），拼音简码：`sql/pinyin-to-initials.sql`

---

## 6. 前端页面地图

| 分组 | 页面数 | 主要内容 |
|---|---|---|
| `register` | 13 | 现场登记、单位登记、在检管理、检前问诊、个人登记 |
| `md` | 10 | 主数据：体检项目、组合项目、检查单、诊断、模板 |
| `chief` | 9 | 预总检、总检、总审、总检建议 |
| `kb` | 8 | 知识库、诊断规则、阳性规则、判断条件 |
| `unit` | 8 | 单位/合同、单位套餐、名单导入、合同结算 |
| `medicare` | 7 | 打印工作台、样本采集/确认、单位套餐建立与分配、单位结算 |
| `report` | 4 | 报告发放、团体报告、报告模板 |
| `system` | 7 | 用户、角色、机构院区、系统参数、操作日志 |
| `enterprise` | 2 | 企业端相关 |
| `stats` / `positive` / `followup` | 各 1 | 统计看板、阳性提醒、随访 |

---

## 7. 开发约定（改代码前先看）

- **Long 型 ID 一律字符串**：19 位雪花 ID 超出 JS 安全整数，前端禁止 `Number()` 转换，后端 Jackson 全局转 String。
- **输入框统一浮动标签**：全站文本框使用「标签压在输入框上边框线上」的样式，select / 日期 / 数字控件保持原生样式；新页面必须一致。
- **关键动作按钮必须真实执行**：打印/预览/保存这类按钮要真调后端并回传可读回执，不允许只弹「成功」。
- **业务校验前后端双写**：前端拦截 + 后端保存接口兜底（如性别与套餐适用、必填、重复体检）。
- **金额与检验值用 BigDecimal**，时间统一 `LocalDateTime`；禁止物理删除、禁止外键。
- **Controller 只做校验与调用**，业务判断放 Service。
- 前端「查看人员档案」统一用 `@/components/reg/ArchiveDialog.vue`，不要另写弹窗。

换环境要改的地方：数据库 → `hms-admin-api/src/main/resources/application.yml`；前端代理 → `vite.config.js`（支持 `VITE_BACKEND` 环境变量覆盖）。

---

## 8. 文档索引（都在本目录）

| 文档 | 内容 |
|---|---|
| `现场登记3-后端接口说明.md` | 现场登记页对接的接口契约 |
| `页面后端接口-单位登记1-在检管理1-科室体检1.md` | 三个页面的接口清单 |
| `阳性规则接入说明.md` | 阳性判定规则接入方式 |
| `诊断判断条件自动生成说明.md` | 诊断条件生成逻辑（配套 `诊断判断条件清单.csv`） |
| `报告模板-榆中版-iText实现说明.md` | 报告模板与 iText 出 PDF 方案 |
| `docs/导检单五版式说明.md` | 导检单 5 种版式对比（含 HTML/iText/积木三种实现样例） |
| `docs/复检流程-后端实现与合规映射.md` | 复检流程与合规要求对照 |
| `docs/阳性待处理提醒-后端实现与数据库说明.docx` | 阳性提醒落库说明 |
| `docs/检前问诊-方案1~5*.html` | 检前问诊 5 套交互方案原型 |
| `docs/团体报告-方案12-向导书.html` | 团体报告向导式方案 |
| `docs/README-20261216-归档.md` | 上一版本 README（后端历史记录与早期实测） |
| `健康管理系统-功能与界面清单.xlsx` | 功能与界面对照清单 |

---

## 9. 常见问题

| 现象 | 处理 |
|---|---|
| 后端起不来、报 `Access denied for user 'hms'` | 连错实例了：`hms` 库在 **3306 的 mysql8**，不在 MySQL57 |
| 直接 curl 后端接口返回 500 / 未登录 | JWT 过滤器拦截，属正常；带 token 或从前端访问 |
| 日志刷 `AmqpConnectException: Connection refused` | 本机没装/没启 RabbitMQ，不影响登记与查询 |
| 启动 MySQL57 服务提示拒绝访问 / 错误 5 | 需要管理员权限，用 UAC 提权启动 |
| 端口冲突排查 | `Get-NetTCPConnection -State Listen -LocalPort 3306,3307,8079,5173` |
| 前端页面改了不生效 | Vite 热更新失效时重启 dev server；注意当前跑的是 5173 还是 5172 |

---

## 10. 联系群

有问题、要需求、要提 Bug，扫码进群：

![体检系统联系群](docs/contact-wechat-group.png)

> 二维码原件：`docs/contact-wechat-group.png`，换群时直接替换这张图即可。
