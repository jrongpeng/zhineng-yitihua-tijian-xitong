# 客服机器人（ai-assistant）— 方案 B 落地说明

> 形态：**Rasa 只做「意图识别 + 槽位抽取」，业务判断全部在 Java 后端**。
> Rasa 不装、挂掉、超时，四件事照样能用（自动降级成本地关键词规则）。

## 目录

```
ai-assistant/
├─ rasa-zh-exam-bot/          # NLU 侧（本机已实跑；内网也可 docker compose 一键起）
│  ├─ config.yml              # jieba 中文分词 + DIET 分类器
│  ├─ config.no-jieba.yml     # 不想装 jieba 时的纯字级备选
│  ├─ domain.yml              # 17 意图 / 9 实体 / 10 槽位 / 1 表单
│  ├─ data/nlu.yml            # 中文例句 + 查找表 + 同义词 + 正则（改完要重训）
│  ├─ data/rules.yml          # 规则（表单提交、四能力直通）
│  ├─ actions/actions.py      # Python 版业务实现（方案 B 下不启用，仅留作对照/兜底）
│  ├─ start-rasa.ps1          # 【Windows】一键起 5005（自动打补丁 + 就绪自检）
│  ├─ train-rasa.ps1          # 【Windows】一键重训 models\exam-zh.tar.gz
│  ├─ .venv/                  # Python 3.10.22 + rasa 3.6.21（不提交 git）
│  ├─ models/exam-zh.tar.gz   # 训练产物（25.7MB，不提交 git）
│  ├─ Dockerfile.rasa         # 官方镜像 + pip install jieba
│  └─ docker-compose.yml      # rasa + action_server（含 Ollama 注释块）
└─ README.md                  # 本文件
```

配套脚本（在仓库根 `scripts/` 下）：

| 文件 | 作用 |
|---|---|
| `scripts/patch-rasa-win.py` | 修 Rasa 3.6 在 Windows 解压模型失败（`WinError 123`）的 bug，幂等 |
| `scripts/build-assistant-panel.js` | 把 `assistant-bot-prototype.html` 转成面板版 `public/prototypes/assistant-bot-panel.html` |
| `scripts/sync-assistant-knowledge.js` | 把原型里的 GUIDE/TROUBLE 同步进后端 `knowledge.json` |

业务代码在 Java 侧：

| 文件 | 作用 |
|---|---|
| `hms-admin-api/.../controller/AssistantController.java` | HTTP 入口 `/admin/assistant/**` |
| `hms-admin-api/.../service/AssistantService.java` | 套餐打分推荐（读 `pe_package`）、主检判读、意图路由、Rasa 转发 |
| `hms-admin-api/.../service/AssistantKnowledge.java` | 知识库加载与检索（指南/排障/判读规则） |
| `hms-admin-api/src/main/resources/assistant/knowledge.json` | **所有文案与规则**，改它即可，不用改代码 |

## 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/admin/assistant/chat` | 统一入口，body `{text, sessionId}`，返回 `intent / confidence / reply / data` |
| POST | `/admin/assistant/package/recommend` | 问卷推荐套餐，body `{sex,age,budget,purpose,gynOk,marital,risks[],symptoms[]}` |
| GET | `/admin/assistant/guide?q=` | 操作指南检索，返回 `hit` + `all` |
| GET | `/admin/assistant/guide/{id}` | 按模块取指南（combo/register/unit/charge/print/report/setting） |
| POST | `/admin/assistant/doctor/interpret` | 体检值判读，body `{text}`，返回 `{item,value,unit,grade,say}` |
| GET | `/admin/assistant/report/trouble?q=` | 报告排障检索 |
| GET | `/admin/assistant/knowledge/{guide,trouble,doctor}` | 全量条目（前端首屏） |
| POST | `/admin/assistant/reload` | 重载 knowledge.json + 清套餐缓存 |

统一返回体 `R`：`{code:"0", message:"success", data:{...}}`。

### 推荐算法口径

1. **硬过滤**：`pe_package.status_flag = 1`；性别 `sex_flag`（0 不限 / 1 男 / 2 女）不匹配即排除；问卷选「暂不做妇科」时排除组合里含 妇科/TCT/HPV/白带/宫颈 的套餐。
2. **打分**（越高越靠前）：
   - 用途：入职/公务员 → `package_type=4` +34、名称含「入职/招工/入户」+42（公务员场景「公务员」+45）；常规 → type=1 +24；深度 → 组合数 ≥25 +18、含 CT/MRI +14；高端 → type=3 +32、含胃肠镜 +26；婚育 → 名称含 婚检/婚育/孕前/优生/备孕 +36
   - 预算：≤ 预算 +22；≤1.2 倍 +6；超出 1.2 倍 −28
   - 年龄：名称里的「45岁及以上 / 45岁以下」命中 +14，不符 −34
   - 婚姻：名称「已婚/未婚」与问卷一致 +12，不符 −30
   - 风险/症状：按项目关键词覆盖数 ×7（封顶 30）
   - 丰富度：组合数 ×0.25（封顶 10）；名称含「不做」−40
3. **去重**：库里有 2023版/2026版/无版本号同名套餐，按「去年份 + 妇检=妇科 + 全半角括号归一」后只保留分最高的一个。
4. 结果缓存 5 分钟；改了套餐主数据调 `/admin/assistant/reload`。

## 接 Rasa（已在本机 Windows 实跑）

```yaml
# application.yml
hms:
  assistant:
    rasa:
      url: http://127.0.0.1:5005   # 写 base 即可；写 /model/parse 或 /webhooks/rest/webhook 也能用，服务端统一归一
      timeout-ms: 1500             # 本机 /model/parse 实测 100~300ms
      min-confidence: 0.6          # 低于该置信度不采纳，回退本地规则
```

- 也可用环境变量：`HMS_ASSISTANT_RASA_URL=http://127.0.0.1:5005`
- **方案 B 只用 NLU**，所以 Java 调的是 `POST /model/parse`（请求体 `{"text":"..."}`，返回 `intent.name / confidence / entities`），**不走** `/webhooks/rest/webhook` —— 那个端点只回 bot responses，拿不到 intent，配了也永远降级。
- Rasa 置信度低于 `min-confidence`、或判成 `out_of_scope` / `nlu_fallback` 时不采纳，交给本地规则再判一次。
- 连接失败或超时 → 静默降级本地规则，对话不报错。响应里 `intentSource` 写明 `rasa` 还是 `local`，一眼能看出走的是哪条。
- Rasa 意图名已对齐：`ask_package_recommend / ask_guide / ask_doctor_interpret / ask_report_trouble`。

### 本机（Windows）实跑：两条命令

一次性环境（重装机器时照做，已做完的跳过）：

| 事项 | 做法 |
|---|---|
| Python 3.10 | 系统 python 是 3.13，Rasa 3.6 只支持 3.8–3.10 → `pip install uv` 后 `uv python install 3.10`，独立解释器落在 `D:\Program\uv-python`（需设 `UV_PYTHON_INSTALL_DIR`，否则 uv 去 C 盘找） |
| venv | `uv venv .venv --python 3.10` |
| 依赖 | `uv pip install "rasa>=3.6,<3.7" jieba`（清华源，168 个包） |
| tensorflow | **必须用 pip 装**：`pip install --force-reinstall --no-cache-dir --no-deps tensorflow-intel==2.12.0 tensorflow==2.12.0`。用 uv 装这两个包会互相覆盖、丢 `__init__.py`，报 `module 'tensorflow' has no attribute 'keras'` |
| 版本锁 | `packaging==21.3`（否则 `LegacyVersion` ImportError）、`setuptools==68.2.2`（uv venv 不含 pkg_resources）、`scikit-learn==1.1.3` |

日常只需要：

```powershell
cd D:\DownLoad\hms-parent\ai-assistant\rasa-zh-exam-bot
.\train-rasa.ps1     # 训练，产物 models\exam-zh.tar.gz（25.7MB，约 2~3 分钟）
.\start-rasa.ps1     # 起 5005，就绪约 45~60 秒，脚本会自己打一条 /model/parse 验证并打印意图
```

### Windows 已知坑（已修；改动在 venv 里，重装 venv 后要重跑补丁）

`rasa run` 日志出现 `No agent loaded`、`/model/parse` 一律 **409 Conflict**：Rasa 解压模型 tar 时用了 `\\?\` 长路径前缀，而 tar 成员名是正斜杠（`components/xxx`），Windows 抛 `[WinError 123]`，模型目录不完整。

修法：把 `rasa/engine/storage/local_model_storage.py` 的 win32 分支改回普通 `tar.extractall(temporary_directory)`。已固化成幂等脚本，**两个 ps1 启动前都会自动跑一次**：

```powershell
cd D:\DownLoad\hms-parent\ai-assistant\rasa-zh-exam-bot
.\.venv\Scripts\python.exe ..\..\scripts\patch-rasa-win.py
```

另一个坑：`config.yml` 里第二个 `CountVectorsFeaturizer` 不能写 `analyzer: jieba`（Rasa 3.6 不支持，会映射成非法值，训练在 `train_CountVectorsFeaturizer` 崩），已改成 `analyzer: word` + `min_ngram: 1 / max_ngram: 2`（jieba 已在上游切好词）。

### 训练与识别效果（本机实测）

- 训练 161 秒，DIET 120 epochs，末轮 `t_loss=1.58 i_acc=1`，产物 25.7MB
- 解析延迟 100~300ms，远低于 1500ms 超时线
- 抽查 8 条全对：

| 输入 | 意图 | 置信度 |
|---|---|---|
| 我想给父母买个全面点的体检套餐 | `ask_package_recommend` | 0.95 |
| 组合项目怎么加体检项目 | `ask_guide` | 0.99 |
| 血压 152 96 算不算高 | `ask_doctor_interpret` | 1.00 |
| 报告列表里查不到人 | `ask_report_trouble` | 1.00 |
| 我是男的，40岁 | `inform_age` | 0.95 |
| 预算 3000 以内 | `inform_budget` | 1.00 |
| 你好 | `greet` | 1.00 |
| 今天天气怎么样 | `out_of_scope` → 回退本地 `unknown` | 0.99 |

### Docker 方式（Linux 内网部署仍可选）

```powershell
cd D:\DownLoad\hms-parent\ai-assistant\rasa-zh-exam-bot
docker compose up -d rasa          # 只用 NLU，不启 action_server（方案 B）
docker exec -it rasa-zh-exam-bot-rasa-1 rasa train
```

> Windows 上没有 docker / WSL 也能跑（就是上面 uv + 独立 3.10 那套）；
> Docker 只是 Linux 内网批量部署时更省事的选择。

## 前端

原型 `assistant-bot-prototype.html` 已改为**优先后端接口、失败回落本地内置样例**：

- `file://` 打开时请求 `http://127.0.0.1:8079`（后端已开全局 CORS，允许 `Origin: null`）
- 挂在 5172/5173 下时走同源 `/admin/assistant/*`（Vite 已代理 `/admin` → 8079）
- 推荐结果底部会标「数据源：后端真实套餐库」或「本地内置样例」，一眼能看出通没通

### 已接入 hms-admin-web（5173）：右下角悬浮球 + 右侧抽屉

| 位置 | 说明 |
|---|---|
| `hms-admin-web/public/prototypes/assistant-bot-panel.html` | **iframe 用的面板版**，由 `scripts/build-assistant-panel.js` 从原型生成 |
| `scripts/build-assistant-panel.js` | 注入 `panel-mode`：隐藏原型自带的示意系统外壳、隐藏面板内重复头部，面板铺满 iframe |
| `hms-admin-web/src/layout/MainLayout.vue` | `.ai-fab` 悬浮球（右下角，z-index 4000）+ `.ai-drawer` 抽屉（432px，z-index 4100，Esc 关闭，首次打开才创建 iframe） |

改动原型的界面或逻辑后，**必须重跑一次**：

```powershell
node D:\DownLoad\hms-parent\scripts\build-assistant-panel.js
```

两个实现约束（踩过坑，别再改回去）：

1. 悬浮球/抽屉是 `.app` 的**兄弟节点**，主题变量 `--green/--green-d/--line` 定义在 `.app` 内，必须在 `.ai-fab, .ai-drawer` 上再声明一次，否则渐变和边框变量取不到。
2. 抽屉入场动画**只做 transform、不碰 opacity**：若用 opacity 从 0 渐入，一旦动画时间被浏览器冻结（自动化/后台标签）就会永久停在 opacity:0，看起来"点了没反应"。同理不要用 Vue 的 `<transition>` 做显隐，改用 `animation` 或不加动画。

z-index 分层：抽屉 4100 < ElMessageBox 6000 < ElMessage 6100，所以弹窗永远盖在客服抽屉上面，符合全站「提示弹窗在最前」的约定。


## 自测清单（已跑通）

| 场景 | 期望 |
|---|---|
| 女 38 / 深度 / 3500 / 不做妇科 | 精英套餐A（女）不含妇科 2355 排第一 |
| 男 46 / 深度 + 高血压心血管 + 吸烟 | 高知体检男45岁及以上 1066 排第一 |
| 男 25 / 入职 / 600 | 入职（1）325 排第一 |
| 女 30 / 婚育 | 婚育体检套餐（女）2982 排第一 |
| 女 52 / 高端 | 贵宾套餐A（女）含妇科 4952 排第一 |
| 血压 152/96 | C 级 |
| 甲状腺结节 TI-RADS 3 类 6mm | B 级（6–12 个月复查） |
| 「报告列表查不到人」 | 命中对应排障条目 |
| 「怎么添加组合项目」 | 命中「组合项目维护」，入口 `/md/combo` |
