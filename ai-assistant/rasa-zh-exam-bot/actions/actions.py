# -*- coding: utf-8 -*-
"""
体检助手 · Rasa 自定义动作
四大能力：①问卷推荐套餐 ②操作指南 ③主检判读 ④报告排障

设计要点：
1. 全部可离线运行；只有「套餐推荐」会尝试调本系统后端，
   后端不可达时自动回退到内置套餐打分（本地规则），不会白屏或报错。
2. 指南文本与前端原型保持一致，按 hms-admin-web 真实菜单与按钮文案书写。
3. 判读只给分级与建议话术，不替代医生结论。
"""
from __future__ import annotations

import os
import re
import json
import logging
from typing import Any, Dict, List, Optional, Text

import requests
from rasa_sdk import Action, Tracker
from rasa_sdk.events import SlotSet
from rasa_sdk.executor import CollectingDispatcher
from rasa_sdk.forms import FormValidationAction

logger = logging.getLogger(__name__)

# 本系统后端（内网）。可通过环境变量覆盖；为空或不可达时走本地兜底。
ASSISTANT_API = os.getenv(
    "ASSISTANT_API",
    "http://host.docker.internal:8079/api/assistant/package/recommend",
)
API_TIMEOUT = float(os.getenv("ASSISTANT_API_TIMEOUT", "1.5"))


# ============================================================
# 工具：中文数字 / 区间解析
# ============================================================
CN_DIGITS = {"零": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
             "五": 5, "六": 6, "七": 7, "八": 8, "九": 9}
CN_UNITS = {"十": 10, "百": 100, "千": 1000, "万": 10000}


def cn_to_int(text: str) -> Optional[int]:
    """把中文数字转 int：支持「两千」「一千五」「两百五」「十五」「一千五百」。

    口语里「一千五」= 1500（省略了「百」），所以末尾个位数要按上一个
    单位的下级单位补位，不能简单相加。
    """
    if not text:
        return None
    if text.isdigit():
        return int(text)
    total, number, last_unit = 0, 0, 0
    for ch in text:
        if ch in CN_DIGITS:
            number = CN_DIGITS[ch]
        elif ch in CN_UNITS:
            unit = CN_UNITS[ch]
            if number == 0:
                number = 1
            total += number * unit
            last_unit, number = unit, 0
        else:
            continue
    if number:
        if last_unit >= 100 and number < 10:
            total += number * (last_unit // 10)   # 一千五 -> 1000 + 5*100
        else:
            total += number
    return total or None


def parse_number(text: str) -> Optional[float]:
    """从一句中文里取第一个金额/数值：支持 2000 / 两千 / 1.5 千 / 3k。"""
    if not text:
        return None
    m = re.search(r"(\d+(?:\.\d+)?)\s*([kK千万])?", text)
    if m:
        val = float(m.group(1))
        unit = m.group(2)
        if unit in ("k", "K", "千"):
            val *= 1000
        elif unit == "万":
            val *= 10000
        return val
    m = re.search(r"([零一二两三四五六七八九十百千万]{1,6})", text)
    if m:
        v = cn_to_int(m.group(1))
        return float(v) if v else None
    return None


def parse_range(text: str) -> Optional[float]:
    """「1500 到 3000」「1500-3000」取中位数；单个值直接返回。"""
    nums = [float(x) for x in re.findall(r"\d{3,6}", text or "")]
    if len(nums) >= 2 and re.search(r"[-~到至]", text):
        return (nums[0] + nums[1]) / 2
    if nums:
        return nums[0]
    return parse_number(text)


PURPOSE_ALIAS = {
    "entry": ["入职", "招工", "公司要求"],
    "civil": ["公务员", "考公"],
    "marriage": ["婚", "备孕", "孕前"],
    "deep": ["深度", "全面", "筛查"],
    "premium": ["高端", "胃肠镜", "贵宾"],
    "routine": ["常规", "年度", "普通体检"],
}


def normalize_purpose(value: Any, raw_text: str = "") -> Optional[str]:
    """槽位值可能是中文原文，也可能已经是对齐后的键名，统一成键名。"""
    if value:
        v = str(value)
        if v in PURPOSE_ALIAS:
            return v
        for key, words in PURPOSE_ALIAS.items():
            if any(w in v for w in words):
                return key
    for key, words in PURPOSE_ALIAS.items():
        if any(w in (raw_text or "") for w in words):
            return key
    return None


# ============================================================
# 能力①：套餐推荐
# 本地兜底的套餐库（与 pe_package 对齐的精简快照；线上以后端返回为准）
# ============================================================
PACKAGES: List[Dict[str, Any]] = [
    {"code": "000020", "name": "入职体检套餐", "price": 325, "sex": "0", "min": 0, "max": 99,
     "cat": "入职体检", "level": 0, "tags": ["入职", "基础", "肝功", "胸片"]},
    {"code": "000021", "name": "公务员体检（男）", "price": 470, "sex": "1", "min": 18, "max": 45,
     "cat": "入职体检", "level": 0, "tags": ["公务员", "基础", "胸片", "心电图"]},
    {"code": "000022", "name": "公务员体检（已婚女）", "price": 470, "sex": "2", "min": 18, "max": 45,
     "cat": "入职体检", "level": 0, "tags": ["公务员", "妇科", "胸片"]},
    {"code": "000319", "name": "优选套餐A（男）", "price": 795, "sex": "1", "min": 20, "max": 60,
     "cat": "健康体检", "level": 1, "tags": ["常规", "肝功", "血脂", "彩超", "心电图"]},
    {"code": "000320", "name": "优选套餐A（女，不含妇科）", "price": 795, "sex": "2", "min": 20, "max": 60,
     "cat": "健康体检", "level": 1, "tags": ["常规", "肝功", "血脂", "彩超", "甲状腺"]},
    {"code": "000321", "name": "优选套餐A（女含妇科）", "price": 866, "sex": "2", "min": 20, "max": 60,
     "cat": "健康体检", "level": 1, "tags": ["常规", "妇科", "彩超", "甲状腺"]},
    {"code": "000322", "name": "优选套餐B（男）", "price": 1615, "sex": "1", "min": 25, "max": 65,
     "cat": "健康体检", "level": 1, "tags": ["深度", "肿瘤标志物", "颈动脉彩超", "心脏彩超"]},
    {"code": "000323", "name": "优选套餐B（女，不含妇科）", "price": 1568, "sex": "2", "min": 25, "max": 65,
     "cat": "健康体检", "level": 1, "tags": ["深度", "肿瘤标志物", "颈动脉彩超", "乳腺彩超"]},
    {"code": "000324", "name": "优选套餐B（女含妇科）", "price": 1752, "sex": "2", "min": 25, "max": 65,
     "cat": "健康体检", "level": 1, "tags": ["深度", "妇科", "乳腺彩超", "肿瘤标志物"]},
    {"code": "000325", "name": "精英套餐A（男）", "price": 2318, "sex": "1", "min": 30, "max": 70,
     "cat": "健康体检", "level": 2, "tags": ["深度", "颈动脉彩超", "心脏彩超", "同型半胱氨酸", "经颅多普勒"]},
    {"code": "000326", "name": "精英套餐A（女，不含妇科）", "price": 2355, "sex": "2", "min": 30, "max": 70,
     "cat": "健康体检", "level": 2, "tags": ["深度", "颈动脉彩超", "心脏彩超", "同型半胱氨酸", "乳腺彩超"]},
    {"code": "000327", "name": "精英套餐A（女含妇科）", "price": 2572, "sex": "2", "min": 30, "max": 70,
     "cat": "健康体检", "level": 2, "tags": ["深度", "妇科", "乳腺彩超", "心脏彩超"]},
    {"code": "000328", "name": "精英套餐B（男）", "price": 2977, "sex": "1", "min": 35, "max": 75,
     "cat": "健康体检", "level": 2,
     "tags": ["深度", "同型半胱氨酸", "颈动脉彩超", "心脏彩超", "经颅多普勒", "肺低剂量CT"]},
    {"code": "000329", "name": "精英套餐B（女，不含妇科）", "price": 3062, "sex": "2", "min": 35, "max": 75,
     "cat": "健康体检", "level": 2,
     "tags": ["深度", "同型半胱氨酸", "颈动脉彩超", "心脏彩超", "乳腺彩超", "肺低剂量CT"]},
    {"code": "000330", "name": "精英套餐B（女含妇科）", "price": 3291, "sex": "2", "min": 35, "max": 75,
     "cat": "健康体检", "level": 2, "tags": ["深度", "妇科", "乳腺钼靶", "肺低剂量CT", "心脏彩超"]},
    {"code": "000331", "name": "婚育套餐（男）", "price": 2678, "sex": "1", "min": 22, "max": 45,
     "cat": "健康体检", "level": 2, "tags": ["婚育", "备孕", "精液分析", "优生", "传染病"]},
    {"code": "000332", "name": "婚育套餐（女）", "price": 2982, "sex": "2", "min": 22, "max": 45,
     "cat": "健康体检", "level": 2, "tags": ["婚育", "备孕", "优生", "妇科", "甲状腺"]},
    {"code": "000338", "name": "贵宾套餐A（男）", "price": 4335, "sex": "1", "min": 35, "max": 80,
     "cat": "贵宾", "level": 3, "tags": ["高端", "心脏彩超", "颈动脉", "肿瘤标志物", "头颅MR"]},
    {"code": "000340", "name": "贵宾套餐A（女含妇科）", "price": 4952, "sex": "2", "min": 35, "max": 80,
     "cat": "贵宾", "level": 3, "tags": ["高端", "妇科", "乳腺钼靶", "头颅MR", "肿瘤标志物"]},
    {"code": "000343", "name": "高端套餐A（男）", "price": 8786, "sex": "1", "min": 40, "max": 85,
     "cat": "贵宾", "level": 4, "tags": ["高端", "胃肠镜", "冠脉CTA", "头颅MR", "肿瘤标志物"]},
    {"code": "000346", "name": "高端套餐B（女）", "price": 11580, "sex": "2", "min": 40, "max": 85,
     "cat": "贵宾", "level": 4, "tags": ["高端", "胃肠镜", "妇科", "冠脉CTA", "头颅MR"]},
]

# 症状/风险 → 关键项目关键词
SYMPTOM_NEED = {
    "头晕": ["经颅多普勒", "颈动脉", "头颅MR", "同型半胱氨酸"],
    "头痛": ["经颅多普勒", "头颅MR", "颈动脉"],
    "胸闷": ["心脏彩超", "心电图", "冠脉CTA", "心肌酶"],
    "心慌": ["心脏彩超", "心电图", "甲功", "动态心电"],
    "血压高": ["同型半胱氨酸", "心脏彩超", "颈动脉", "肾动脉"],
    "血糖高": ["糖化血红蛋白", "胰岛素", "尿微量白蛋白"],
    "胃不舒服": ["胃肠镜", "幽门螺杆菌", "胃功能"],
    "反酸": ["胃肠镜", "幽门螺杆菌"],
    "咳嗽": ["肺低剂量CT", "肺功能"],
    "抽烟": ["肺低剂量CT", "肺功能"],
    "腰疼": ["腰椎", "泌尿系彩超", "肾功能"],
    "脂肪肝": ["肝脏彩超", "肝功", "血脂"],
}

BUDGET_BANDS = [(600, 0), (1600, 1), (3500, 2), (7000, 3), (10**9, 4)]


def _score_package(pkg: Dict[str, Any], gender: str, age: Optional[float],
                   budget: Optional[float], purpose: Optional[str],
                   symptoms: List[str], gyn_ok: str = "yes") -> float:
    score = 0.0
    # 性别硬过滤由调用方处理；这里只加分
    # 目的
    if purpose == "entry" and pkg["cat"] == "入职体检":
        score += 55
    if purpose == "civil" and "公务员" in pkg["name"]:
        score += 55
    if purpose == "marriage" and "婚育" in pkg["name"]:
        score += 60
    if purpose == "deep" and pkg["level"] in (2, 3):
        score += 26
    if purpose == "premium":
        score += 30 if "胃肠镜" in pkg["tags"] else 6
    if purpose == "routine" and pkg["level"] == 1:
        score += 20
    # 预算
    if budget:
        if pkg["price"] <= budget:
            score += 18
        elif pkg["price"] <= budget * 1.2:
            score -= 6
        else:
            score -= 20
    # 年龄
    if age is not None:
        if age <= pkg["min"] or age >= pkg["max"]:
            score -= 10
        if age >= 45 and any(t in pkg["tags"] for t in ("颈动脉彩超", "心脏彩超", "肺低剂量CT")):
            score += 8
        if age >= 55 and any(t in pkg["tags"] for t in ("头颅MR", "冠脉CTA", "胃肠镜")):
            score += 8
        if age <= 30 and "胃肠镜" in pkg["tags"]:
            score -= 8
    # 症状
    hit = 0
    need_hits: List[str] = []
    for s in symptoms or []:
        for need in SYMPTOM_NEED.get(s, []):
            if any(need in t for t in pkg["tags"]):
                hit += 5
                need_hits.append(need)
    score += min(hit, 15)
    # 女性明确要做妇科时，优先含妇科的版本（同价位下更全面）
    if gender == "2" and gyn_ok == "yes" and "妇科" in pkg["tags"]:
        score += 6
    return score


class ActionRecommendPackage(Action):
    """问卷结束 → 给出 top3 套餐 + 命中项 + 禁忌提示。"""

    def name(self) -> Text:
        return "action_recommend_package"

    async def run(self, dispatcher: CollectingDispatcher, tracker: Tracker,
                  domain: Dict[Text, Any]) -> List[Dict[Text, Any]]:
        gender_raw = tracker.get_slot("gender")
        gender = "1" if str(gender_raw).lower() in ("male", "男", "男性") else "2"
        age = tracker.get_slot("age")
        budget = tracker.get_slot("budget")
        purpose = normalize_purpose(tracker.get_slot("purpose"), tracker.latest_message.get("text", ""))
        symptoms = tracker.get_slot("symptoms") or []
        if isinstance(symptoms, str):
            symptoms = [symptoms]

        payload = {
            "gender": "1" if gender == "1" else "2",
            "age": age,
            "budget": budget,
            "purpose": purpose,
            "symptoms": symptoms,
            "gynOk": str(tracker.get_slot("gyn_ok") or "yes"),
        }

        result = self._call_backend(payload) or self._local_recommend(payload)
        dispatcher.utter_message(text=result)
        return [SlotSet("last_recommend", result[:500])]

    @staticmethod
    def _call_backend(payload: Dict[str, Any]) -> Optional[str]:
        if not ASSISTANT_API:
            return None
        try:
            resp = requests.post(ASSISTANT_API, json=payload, timeout=API_TIMEOUT)
            if resp.status_code != 200:
                return None
            data = resp.json()
            return data.get("text") if isinstance(data, dict) else None
        except Exception as e:  # 网络不可达 / 后端未起，静默回退
            logger.warning("assistant backend unavailable, fallback to local rules: %s", e)
            return None

    @staticmethod
    def _local_recommend(payload: Dict[str, Any]) -> str:
        gender = str(payload.get("gender") or "0")
        age = payload.get("age")
        budget = payload.get("budget")
        purpose = payload.get("purpose")
        symptoms = payload.get("symptoms") or []
        gyn_ok = str(payload.get("gynOk") or "yes")

        def sex_ok(pkg: Dict[str, Any]) -> bool:
            if str(pkg["sex"]) == "0":
                return True
            return str(pkg["sex"]) == gender

        def gyn_ok_rule(pkg: Dict[str, Any]) -> bool:
            if gender == "1" or gyn_ok == "yes":
                return True
            return not any(k in pkg["tags"] for k in ("妇科", "TCT", "HPV"))

        pool = [p for p in PACKAGES if sex_ok(p) and gyn_ok_rule(p)]
        ranked = sorted(
            pool,
            key=lambda p: _score_package(p, gender, age, budget, purpose, symptoms, gyn_ok),
            reverse=True)[:3]
        if not ranked:
            return "按这些条件没匹配到合适的套餐，建议现场登记时按科室临时组合项目。"

        lines = ["按你的情况，我选了这几个（价格以院内套餐库为准）："]
        for i, p in enumerate(ranked, 1):
            mark = "【最匹配】" if i == 1 else f"【备选{i}】"
            lines.append(f"{mark}{p['name']}  ¥{p['price']:,}  编码 {p['code']}")
            lines.append(f"    包含：{'、'.join(p['tags'][:6])}")
        if gender == "2" and gyn_ok == "no":
            lines.append("说明：已按“暂不做妇科”排除含妇科/TCT/HPV 的套餐。")
        lines.append("提示：孕妇、备孕、哺乳期请提前告知，胸片/CT/骨密度/碳14 需改期或更换项目。")
        return "\n".join(lines)


class ValidatePackageQuiz(FormValidationAction):
    """动态槽位：女性才追问妇科；年龄/预算做归一化校验。"""

    def name(self) -> Text:
        return "validate_package_quiz"

    async def required_slots(self, domain_slots: List[Text], tracker: Tracker,
                             domain: Dict[Text, Any]) -> List[Text]:
        slots = list(domain_slots)
        gender = str(tracker.get_slot("gender") or "").lower()
        if gender in ("female", "女", "女性") and "gyn_ok" not in slots:
            slots.append("gyn_ok")
        return slots

    async def validate_gender(self, slot_value: Any, dispatcher: CollectingDispatcher,
                              tracker: Tracker, domain: Dict[Text, Any]) -> Dict[Text, Any]:
        v = str(slot_value)
        if v in ("male", "男", "男性"):
            return {"gender": "male"}
        if v in ("female", "女", "女性"):
            return {"gender": "female"}
        dispatcher.utter_message(text="受检人是男性还是女性？")
        return {"gender": None}

    async def validate_age(self, slot_value: Any, dispatcher: CollectingDispatcher,
                           tracker: Tracker, domain: Dict[Text, Any]) -> Dict[Text, Any]:
        raw = str(slot_value)
        age = parse_number(raw)
        if age is None or age < 1 or age > 110:
            dispatcher.utter_message(text="年龄填数字就好，比如 46。")
            return {"age": None}
        return {"age": float(int(age))}

    async def validate_budget(self, slot_value: Any, dispatcher: CollectingDispatcher,
                              tracker: Tracker, domain: Dict[Text, Any]) -> Dict[Text, Any]:
        raw = str(slot_value)
        budget = parse_range(raw)
        if budget is None or budget <= 0:
            dispatcher.utter_message(text="预算填个金额就行，比如 2000。")
            return {"budget": None}
        return {"budget": float(budget)}

    async def validate_purpose(self, slot_value: Any, dispatcher: CollectingDispatcher,
                               tracker: Tracker, domain: Dict[Text, Any]) -> Dict[Text, Any]:
        key = normalize_purpose(slot_value, tracker.latest_message.get("text", ""))
        if key is None:
            dispatcher.utter_message(
                text="目的说一下就好：入职招工 / 公务员 / 婚育备孕 / 深度筛查 / 高端含胃肠镜 / 年度常规。")
            return {"purpose": None}
        return {"purpose": key}

    async def validate_gyn_ok(self, slot_value: Any, dispatcher: CollectingDispatcher,
                              tracker: Tracker, domain: Dict[Text, Any]) -> Dict[Text, Any]:
        raw = str(slot_value)
        if re.search(r"不做|暂不|跳过|不用", raw):
            return {"gyn_ok": "no"}
        if re.search(r"做|查|可以|要", raw):
            return {"gyn_ok": "yes"}
        return {"gyn_ok": "yes"}


# ============================================================
# 能力②：操作指南（文案与 hms-admin-web 实际界面一致）
# ============================================================
GUIDE: Dict[str, Dict[str, Any]] = {
    "combo": {
        "name": "组合项目维护",
        "keywords": ["组合", "明细", "添加项目", "ZH"],
        "steps": [
            "入口：主数据管理 →「主数据·组合项目」（/md/combo），右上角「新增」，打开主从同屏编辑页：左边主信息、右边明细。",
            "左侧填主信息：组合编码（自动 ZH + 6 位流水，可点「重取」或手工改写）、组合名称、简码（名称失焦自动生成）、拼音码、执行科室（可搜索下拉）、性别限制、婚姻限制。",
            "价格方式选「明细汇总」时组合价格只读、随明细实时重算；选「手工定价」才可手工填组合价格。",
            "右侧「组合项目明细 · 体检项目」点「添加体检项目」→ 候选弹窗按名称/编码模糊搜索、勾选多条 →「加入明细」。",
            "明细行可改单价、数量，打开「默认勾选」，用 ↑↓ 调排序，可整行删除或批量删除；单价过期可点「同步最新价」。",
            "没有明细不能保存——保存按钮置灰并提示「至少添加 1 条明细才能保存」；确认后点「保存」或「保存并继续新增」。",
            "给已有组合加项目：列表行「更多 → 体检项目」，或展开行首箭头进「组合项目明细」，点「修改体检项目明细」→「添加体检项目」→「加入明细(N)」→「保存」。",
            "收费项目明细是另一个页签：没维护过就按体检项目价格自动生成，手工保存后覆盖；被套餐引用的组合禁止删除，只能停用。",
        ],
    },
    "register": {
        "name": "现场登记",
        "keywords": ["登记", "身份证", "读卡", "F2", "套餐"],
        "steps": [
            "打开「现场登记」，证件号码框录入身份证后回车：校验位通过会自动带出出生日期、性别、年龄，并按证件号查历史档案回填手机号等空字段。",
            "选单位：工作单位是可搜索下拉，显示「单位名称｜合同名称」，选合同后顶部标题变成「现场登记（单位名称）」。",
            "选套餐与项目：点「浏览全部项目 (F2)」进入选择视图（左科室导航 + 右表格，勾选即选中），底部实时显示已选 N 项与合计。",
            "若所选组合与已选组合有相同体检项目，会弹「组合项目明细重复」并阻止加入。",
            "收费结算：按钮文案取决于系统参数 settle.charge.mode——「结算+收费」显示「收费并打印导检单」，同时写收费表与结算表；分开模式显示「结算+导检单」，只写结算表。",
            "保存后打印导检单，体检号生成，人员进入在检管理。",
        ],
    },
    "unit_pkg": {
        "name": "单位登记与套餐",
        "keywords": ["单位", "合同", "协议单价", "单位套餐"],
        "steps": [
            "单位登记1 左侧分组树筛选，中间单位列表，右侧该单位的合同；合同「配置」进入套餐配置。",
            "单位套餐「原价」取组合标准价，「协议单价」默认等于组内各体检项目单价相加，可手工改；套餐整体协议单价默认 Σ 组合协议单价。",
            "单位套餐只挑已建好的组合，不在这里新建组合——组合及其体检项目统一在「主数据·组合项目」维护。",
            "人员名单导入：导入抽屉「字段映射」可增删行并保存到 sys_import_mapping（biz_code=unit_roster），解析与模板下载都按库里的映射走。",
            "同一单位多个合同按新建日期倒序，已结束合同不进搜索结果。",
        ],
    },
    "charge": {
        "name": "收费与结算",
        "keywords": ["收费", "结算", "支付方式", "退费"],
        "steps": [
            "个人结算支付方式显示「个人支付」，单位结算显示「单位支付」，不要混。",
            "单位人员必须挂在合同下，人员按合同归属过滤，合同 0 人时名单为空。",
            "settle.charge.mode 决定按钮文案与写表张数，改参数后需刷新页面。",
            "退费/重结走结算单冲红，不要直接改库。",
        ],
    },
    "dept_exam": {
        "name": "科室体检",
        "keywords": ["科室", "录结果", "可检科室", "阳性"],
        "steps": [
            "操作人员的可检科室要与体检科室关联，登录后才会出现可检科室列表（admin 需单独配置）。",
            "切换科室后体检项目要跟随组合项目重新加载，否则会「扫不出项目」。",
            "中间列体检结果只有在对应项目有结果模板或已有结果时才出现下拉，避免误录。",
            "阳性待处理是整体一栏的抽屉提示，可暂时关闭，关闭后顶部保留红色滚动提示卡片。",
        ],
    },
    "chief": {
        "name": "总检与复检",
        "keywords": ["总检", "复检", "复查", "结论", "审核"],
        "steps": [
            "总检选人 → 汇总各科室结果 → 判读异常 → 写总检结论 → 提交总审。",
            "复检：总检界面选复检项目、定复检时间、打印复检通知单；现场登记把体检方式选「复检」，体检号不变，按 round_no 记轮次。",
            "复查明细复用结果表并保存原值快照，科室体检页可选复查轮次，对照原结果/变化列。",
            "检验类复检分 L1 原标本复测、L2 重新采样、L3 同标本加项，不另建申请单。",
        ],
    },
    "report": {
        "name": "报告与打印",
        "keywords": ["报告", "打印", "导检单", "结算单", "条码", "发放"],
        "steps": [
            "报告队列按体检号检索；人员状态与报告打印状态分维度，不要把「待打印」混进人员状态。",
            "导检单、结算单、条码单版式存 sys_slip_template，打印时读表 + 内置默认兜底，改版式要清缓存。",
            "医院名称读系统参数，封面与页眉统一取该参数，不要在模板里写死。",
            "结算单带体检号条形码，与导检单一起打印，不单独预览。",
            "400 人早晨集中到检时瓶颈在打印机，不在服务端，先压测打印机。",
        ],
    },
    "setting": {
        "name": "系统参数",
        "keywords": ["参数", "设置", "医院名称", "打印模式"],
        "steps": [
            "医院名称、打印模式、关闭标签页提示等都放系统参数，改完刷新。",
            "婚姻状况、国籍等下拉固定选项参数化，不要写死在页面。",
            "settle.charge.mode 属于参数，改动影响前台按钮文案。",
        ],
    },
}


class ActionGuideAnswer(Action):
    """按关键词命中指南模块，输出编号步骤。"""

    def name(self) -> Text:
        return "action_guide_answer"

    async def run(self, dispatcher: CollectingDispatcher, tracker: Tracker,
                  domain: Dict[Text, Any]) -> List[Dict[Text, Any]]:
        text = tracker.latest_message.get("text", "")
        topic = tracker.get_slot("guide_topic")
        key = self._match(text, str(topic or ""))
        if not key:
            menu = "、".join(v["name"] for v in GUIDE.values())
            dispatcher.utter_message(text=f"你是问哪个模块？我能答：{menu}。例如“组合项目怎么添加”。")
            return []
        g = GUIDE[key]
        body = "\n".join(f"{i}. {s}" for i, s in enumerate(g["steps"], 1))
        dispatcher.utter_message(text=f"【{g['name']}】操作步骤：\n{body}")
        return [SlotSet("guide_topic", key)]

    @staticmethod
    def _match(text: str, topic: str) -> Optional[str]:
        if topic in GUIDE:
            return topic
        best, best_hit = None, 0
        for key, g in GUIDE.items():
            hit = sum(1 for k in g["keywords"] if k in text)
            if hit > best_hit:
                best, best_hit = key, hit
        return best


# ============================================================
# 能力③：主检判读
# ============================================================
class ActionDoctorInterpret(Action):
    """把「血压 152/96」这类文本按规则分级 A–D 并给建议话术。"""

    def name(self) -> Text:
        return "action_doctor_interpret"

    async def run(self, dispatcher: CollectingDispatcher, tracker: Tracker,
                  domain: Dict[Text, Any]) -> List[Dict[Text, Any]]:
        text = (tracker.latest_message.get("text") or "").strip()
        grade, title, advice = self._interpret(text)
        if grade is None:
            dispatcher.utter_message(
                text="没识别到具体指标。可以这样发：血压 152/96、空腹血糖 7.2、尿酸 486、甲状腺结节 TI-RADS 3 类 6mm。")
            return []
        mark = {"A": "正常", "B": "轻微异常 / 随访", "C": "需复查或专科", "D": "尽快专科处理"}[grade]
        msg = (f"{title}\n分级：{grade}（{mark}）\n判读：{advice}\n"
               f"报告建议结论：「{advice}」\n以上为规则判读，最终以主检医生结合病史的意见为准。")
        dispatcher.utter_message(text=msg)
        return []

    @staticmethod
    def _interpret(text: str):
        def fmt(x):
            """整数不显示 .0（486.0 -> 486，6.0 -> 6）。"""
            try:
                f = float(x)
                return int(f) if f == int(f) else f
            except Exception:
                return x

        # 血压
        m = re.search(r"血压[^\d]{0,6}(\d{2,3})\s*/\s*(\d{2,3})", text)
        if m:
            s, d = int(m.group(1)), int(m.group(2))
            if s >= 160 or d >= 100:
                return "D", f"血压 {s}/{d}", "血压明显升高，建议心内科就诊，复查血压并评估靶器官损害。"
            if s >= 140 or d >= 90:
                return "C", f"血压 {s}/{d}", "血压达高血压诊断界值，建议 1 周内复测血压（非同日 3 次），必要时心内科。"
            if s >= 130 or d >= 85:
                return "B", f"血压 {s}/{d}", "血压正常高值，限盐减重、规律运动，3 个月复查。"
            return "A", f"血压 {s}/{d}", "血压正常。"
        # 空腹血糖
        m = re.search(r"(空腹血糖|血糖)[^\d]{0,6}(\d+(?:\.\d+)?)", text)
        if m:
            v = float(m.group(2))
            if v >= 7.0:
                return "C", f"空腹血糖 {fmt(v)}", "空腹血糖达糖尿病诊断界值，建议内分泌科就诊，复查空腹血糖与糖化血红蛋白。"
            if v >= 6.1:
                return "B", f"空腹血糖 {fmt(v)}", "空腹血糖受损，控制饮食、增加运动，3–6 个月复查血糖与糖化血红蛋白。"
            return "A", f"空腹血糖 {fmt(v)}", "空腹血糖正常。"
        # 尿酸
        m = re.search(r"尿酸[^\d]{0,6}(\d+(?:\.\d+)?)", text)
        if m:
            v = float(m.group(1))
            if v >= 540:
                return "C", f"尿酸 {fmt(v)}", "高尿酸血症，建议低嘌呤饮食、多饮水，必要时风湿免疫科就诊。"
            if v >= 420:
                return "B", f"尿酸 {fmt(v)}", "尿酸偏高，控制嘌呤摄入、戒酒，3 个月复查。"
            return "A", f"尿酸 {fmt(v)}", "尿酸正常。"
        # 甘油三酯
        m = re.search(r"甘油三酯[^\d]{0,6}(\d+(?:\.\d+)?)", text)
        if m:
            v = float(m.group(1))
            if v >= 5.6:
                return "C", f"甘油三酯 {fmt(v)}", "重度升高，需警惕急性胰腺炎，建议内科就诊并复查血脂。"
            if v >= 1.7:
                return "B", f"甘油三酯 {fmt(v)}", "血脂偏高，控制油脂与酒精摄入，3 个月复查血脂。"
            return "A", f"甘油三酯 {fmt(v)}", "甘油三酯正常。"
        # 转氨酶
        m = re.search(r"(ALT|谷丙转氨酶|转氨酶)[^\d]{0,6}(\d+(?:\.\d+)?)", text, re.I)
        if m:
            v = float(m.group(2))
            if v >= 120:
                return "C", f"转氨酶 {fmt(v)}", "转氨酶明显升高，建议消化/肝病科就诊，完善肝炎病毒与腹部超声。"
            if v >= 50:
                return "B", f"转氨酶 {fmt(v)}", "转氨酶轻度升高，戒酒、避免肝损药物，1–3 个月复查。"
            return "A", f"转氨酶 {fmt(v)}", "转氨酶正常。"
        # 甲状腺结节
        m = re.search(r"结节.*?(TI-?RADS)\s*([0-9]{1,2})\s*类?.*?(\d+(?:\.\d+)?)\s*mm", text, re.I)
        if m:
            cls, size = int(m.group(2)), float(m.group(3))
            if cls >= 4:
                return "C", f"甲状腺结节 TI-RADS {cls} 类 {fmt(size)}mm", "结节可疑，建议甲状腺外科/超声专科评估，必要时细针穿刺。"
            if cls == 3 or size >= 10:
                return "B", f"甲状腺结节 TI-RADS {cls} 类 {fmt(size)}mm", "结节风险偏低但需随访，建议 6–12 个月复查甲状腺超声。"
            return "A", f"甲状腺结节 TI-RADS {cls} 类 {fmt(size)}mm", "结节小且低风险，年度复查超声即可。"
        # 血红蛋白
        m = re.search(r"血红蛋白[^\d]{0,6}(\d+(?:\.\d+)?)", text)
        if m:
            v = float(m.group(1))
            if v < 90:
                return "C", f"血红蛋白 {fmt(v)}", "中度贫血，建议血液科就诊，查铁代谢、叶酸与维生素 B12。"
            if v < 115:
                return "B", f"血红蛋白 {fmt(v)}", "轻度贫血，注意营养，1–3 个月复查血常规。"
            return "A", f"血红蛋白 {fmt(v)}", "血红蛋白正常。"
        return None, "", ""


# ============================================================
# 能力④：报告排障
# ============================================================
TROUBLE = [
    {"q": "报告列表查不到人", "kw": ["查不到", "找不到", "列表没有"],
     "why": ["未走完总检/总审，未生成报告", "按体检号检索，输入的是姓名或证件号", "单位人员按合同归属过滤，合同选错"],
     "check": ["在检管理1 用体检号搜，看总检状态是否为「已提交/已审核」", "报告管理确认 report 表有该体检号记录"],
     "fix": ["总检未提交 → 先提交总审再出报告", "体检号错 → 用身份证在登记管理反查", "合同不匹配 → 单位人员按合同过滤，重选合同"]},
    {"q": "报告空白 / 白页", "kw": ["空白", "白页", "没内容"],
     "why": ["模板未取到医院名称参数或版式字段缺失", "科室结果未回写，总检无内容可打印"],
     "check": ["系统参数里医院名称是否为空", "sys_slip_template 该版式是否存在、是否被缓存"],
     "fix": ["补参数后清缓存重试", "先确认各科室结果已保存再生成报告"]},
    {"q": "报告打印不出来", "kw": ["打印不出", "打不开", "没反应"],
     "why": ["打印机脱机 / 驱动异常", "PDF 渲染超时（大图、300 份并发）"],
     "check": ["同一打印机打测试页", "单份打印是否正常，判断是并发还是单份问题"],
     "fix": ["单份正常 → 控制并发、错峰打印", "单份也失败 → 换打印机或重启打印服务"]},
    {"q": "导检单条码扫不出", "kw": ["条码", "扫码", "扫不出"],
     "why": ["条码宽度/分辨率与扫码枪不匹配", "条码内容为空或体检号未生成"],
     "check": ["打印预览里条码是否清晰", "该人员体检号是否存在"],
     "fix": ["调整模板条码尺寸与 DPI 后重打", "体检号缺失 → 回登记页重新保存生成"]},
    {"q": "结算单金额和收费对不上", "kw": ["对不上", "金额", "结算单"],
     "why": ["协议单价手工改过，未重算合计", "settle.charge.mode 写表口径不同（结算 / 收费两张表）"],
     "check": ["对照 pe_payment 与 exam_settlement 记录", "看该合同套餐的协议单价与组合行合计"],
     "fix": ["改单价后重新保存套餐，让合计自动重算", "仍不一致 → 以结算表为准出对账单，再核对收费表"]},
    {"q": "发放状态不对", "kw": ["发放", "状态"],
     "why": ["报告打印状态与人员状态是两个维度，混看会误判"],
     "check": ["分别看人员状态（在检/总检/已出报告）与打印状态（待打印/已打印）"],
     "fix": ["按维度分别处理，不要把「待打印」当成人员状态"]},
]


class ActionReportTrouble(Action):
    """按关键词给出「原因 → 检查点 → 处理」。"""

    def name(self) -> Text:
        return "action_report_trouble"

    async def run(self, dispatcher: CollectingDispatcher, tracker: Tracker,
                  domain: Dict[Text, Any]) -> List[Dict[Text, Any]]:
        text = tracker.latest_message.get("text", "")
        best, best_hit = None, 0
        for item in TROUBLE:
            hit = sum(1 for k in item["kw"] if k in text)
            if hit > best_hit:
                best, best_hit = item, hit
        if best is None:
            qs = "、".join(t["q"] for t in TROUBLE)
            dispatcher.utter_message(text=f"你说的是哪一类？常见有：{qs}。")
            return []
        msg = (f"【{best['q']}】\n可能原因：\n" + "\n".join(f"· {x}" for x in best["why"]) +
               "\n先查什么：\n" + "\n".join(f"· {x}" for x in best["check"]) +
               "\n怎么处理：\n" + "\n".join(f"· {x}" for x in best["fix"]))
        dispatcher.utter_message(text=msg)
        return []
