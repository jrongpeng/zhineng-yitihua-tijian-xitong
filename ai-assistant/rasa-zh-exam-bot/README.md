# 体检助手 · Rasa 中文对话机器人（内网离线）

对接体检系统（hms-admin-web / hms-admin-api）的客服机器人骨架，四大能力：

| 能力 | 触发说法示例 | 实现 |
|---|---|---|
| ① 问卷推荐套餐 | “帮我推荐个套餐” | `package_quiz` 表单收 4~5 个槽位 → `action_recommend_package`（调后端，失败用内置套餐打分） |
| ② 操作指南 | “组合项目怎么添加” | `action_guide_answer`，按关键词命中 8 个模块的真实步骤 |
| ③ 主检判读 | “血压 152/96” | `action_doctor_interpret`，8 条规则 + A–D 分级 + 报告话术 |
| ④ 报告排障 | “报告打不出来” | `action_report_trouble`，6 类“原因→查什么→怎么处理” |

**完全离线**：训练、推理、会话存储都在本机，不依赖任何云服务；需要自然语言兜底时再接本机 Ollama。

---

## 1. 目录结构

```
rasa-zh-exam-bot/
├── config.yml            # 主配置（jieba 分词 + DIET + fallback 0.55）
├── config.no-jieba.yml   # 备选：不依赖 jieba，纯字符级特征
├── domain.yml            # 17 意图 / 槽位 / 表单 / 中文回复 / 动作声明
├── credentials.yml       # REST + socket.io 输入通道
├── endpoints.yml         # SQLite 会话存储 + action_endpoint
├── Dockerfile.rasa       # 官方 full 镜像 + pip install jieba
├── docker-compose.yml    # rasa + action_server（可选 ollama）
├── data/
│   ├── nlu.yml           # 152 条中文例句 + 4 张查表 + 8 组同义词 + 3 条正则
│   ├── rules.yml         # 表单激活/提交、四能力直通、打断后继续问卷
│   └── stories.yml       # 3 条 happy path（给 TED 学）
└── actions/
    ├── actions.py        # 4 个自定义 Action + 表单校验 + 中文数字/区间解析
    └── requirements.txt
```

## 2. 跑起来（推荐 Docker，3 条命令）

```bash
cd rasa-zh-exam-bot
docker compose up -d --build     # 首次会先 rasa train 再启动，约 3–8 分钟（CPU）
docker compose logs -f rasa      # 看到 "Rasa server is up and running" 即就绪
```

自测：

```bash
curl -X POST http://localhost:5005/webhooks/rest/webhook \
  -H "Content-Type: application/json" \
  -d '{"sender":"t1","message":"帮我推荐个套餐"}'
```

依次回“男” → “深度筛查” → “46” → “2000”，最后一轮返回（实测输出）：

```
【最匹配】精英套餐A（男）  ¥2,318  编码 000325
    包含：深度、颈动脉彩超、心脏彩超、同型半胱氨酸、经颅多普勒
【备选2】优选套餐B（男）  ¥1,615  编码 000322
【备选3】精英套餐B（男）  ¥2,977  编码 000328
提示：孕妇、备孕、哺乳期请提前告知，胸片/CT/骨密度/碳14 需改期或更换项目。
```

其它已回归的场景（改 `actions.py` 后可直接重跑验证）：

| 输入 | 期望首推 |
|---|---|
| 女 / 38 / 3000 / 深度 / 做妇科 | 精英套餐A（女含妇科）2,572 |
| 女 / 38 / 3000 / 深度 / 暂不做妇科 | 精英套餐A（女，不含妇科）2,355 |
| 男 / 25 / 500 / 入职 | 入职体检套餐 325 |
| 女 / 30 / 3000 / 婚育 / 做妇科 | 婚育套餐（女）2,982 |

> 若 `ASSISTANT_API` 指向的 8079 后端可用，返回内容由后端 `/api/assistant/package/recommend` 决定；
> 不可达时 1.5 秒超时后自动走本地打分，不会报错。

## 3. 不用 Docker（本机 Python）

Rasa 3.6 只支持 **Python 3.8–3.10**（3.11/3.12 装不上，别踩）。

```bash
python3.10 -m venv .venv && source .venv/bin/activate
pip install "rasa==3.6.20" jieba          # 镜像慢就加 -i 国内源
rasa train                                # 产出 models/*.tar.gz
rasa run actions &                        # 5055
rasa run --enable-api --cors "*" --port 5005
```

装不了 jieba 时：把 `config.yml` 换成 `config.no-jieba.yml` 再训练，效果略降但仍可用。

## 4. 接到 5173 前端

前端 `AssistantBot.vue` 不要直连 5005（跨域 + 鉴权），走后端转发一层：

```
浏览器 → POST /api/assistant/chat {sender, message}   （hms-admin-api）
        → 转发 POST http://<rasa>:5005/webhooks/rest/webhook
        → 取返回数组的 text 拼成气泡
```

好处：机器人地址不外露、可加登录校验、可把 `sender` 绑成操作员或体检号。

## 5. 接内网大模型（可选，兜底自然语言）

两条路，按需要选一条：

1. **只让它改写话术**：`endpoints.yml` 打开 `nlg: type: custom` 指向 Ollama 的 OpenAI 兼容接口。
2. **让它兜底答不上来的问题**：在 `action_default_fallback` 里先查知识表 `sys_assistant_kb`，再调 Ollama（`qwen2.5:7b` 这类 7B 模型，CPU 也能跑，回答限 200 字并强制附“请以医生意见为准”）。

## 6. 语料怎么扩（这是准确率的关键）

- 每个意图至少 **10–15 条**，覆盖“正式 / 口语 / 省略”三种说法；现有 152 条是起步量。
- 新说法直接用真实聊天记录里的话，不要自己编书面语。
- 加完跑：
  ```bash
  rasa data validate      # 结构校验
  rasa test nlu --cross-validation   # 看每个意图的 F1，低于 0.7 的补例句
  rasa interactive        # 边聊边纠正，纠正结果可存成新语料
  ```
- 封闭词表（科室名、套餐名、项目名）走 `lookup` 表，从数据库导出后直接贴进 `nlu.yml`，比让模型学更准。

## 7. 已知约束（提前知道，省踩坑）

| 约束 | 说明 |
|---|---|
| Python 版本 | Rasa 3.6 仅支持 3.8–3.10；用 Docker 镜像可规避 |
| Docker 镜像体积 | `rasa/rasa:3.6.20-full` 约 2–3 GB，内网分发建议先 `docker save` 成 tar |
| CPU | `full` 镜像（TensorFlow）要求 x86_64 **支持 AVX**，老赛扬/部分国产 CPU 会直接报错，改用 `rasa/rasa:3.6.20`（sparse 版）需降低 pipeline 依赖 |
| 训练内存 | 单次训练约 800 MB–1.5 GB 内存，2 vCPU/4 GB 的机器够用 |
| 中文分词 | 官方镜像不含 jieba，本仓库用 `Dockerfile.rasa` 装好；也可退到 no-jieba 配置 |
| 数字解析 | “两千”“一千五”“1500 到 3000” 由 `actions.py` 里的 `parse_number/parse_range` 处理，不是模型能力 |
| 会话存储 | 默认 SQLite（`rasa.db`），单机够用；多实例部署换 Redis |
| 判读边界 | 规则判读只给分级与话术，报告结论必须由主检医生确认，界面要写明 |

## 8. 和现有原型的关系

`assistant-bot-prototype.html`（前端原型）的四能力文案与本项目一一对应：
原型里的 `GUIDE / TROUBLE / RULES / PKG` 数据结构，已经分别落到
`actions.py` 的 `GUIDE / TROUBLE / ActionDoctorInterpret / PACKAGES`。
两边要改就一起改，避免“界面说的和机器人答的不一致”。
