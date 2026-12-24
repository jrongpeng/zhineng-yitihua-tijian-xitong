# -*- coding: utf-8 -*-
"""
总检三角色工作台（预备总检1 / 总检工作台1 / 审核工作台1）联调数据生成。

数据来源：pe_person（2000 人）/ pe_exam_order（套餐）/ pe_order_item（应收项目）/ dept_result_record（科室结果）。
产出：general_check_record 2000 条（含预备核对、计数缓存）、general_positive、general_check_diagnosis、general_report 2000 条报告快照。

用法：python scripts/seed_general_check.py [--reset]
"""
import hashlib
import os
import random
import sys
from datetime import datetime, timedelta

import pymysql

DB = dict(host="127.0.0.1", user="hms", password=os.environ.get("HMS_DB_PASSWORD", "CHANGE_ME"), database="hms", charset="utf8mb4")

DOC_DOCTORS = ["陈立群", "周敏华", "徐建国", "何雅琴", "沈志远"]
AUDIT_DOCTORS = ["王慧珍", "罗建平", "郑晓芸"]
PRE_OPERATORS = ["叶晓燕", "钱乐乐", "孙倩"]
CAMPUS = ["滨江院区", "城西院区", "钱江院区", "下沙院区"]

# 诊断库（与 diagnosis_catalog 一致）
DIAG = {
    "D001": ("血常规异常", "建议复查血常规，必要时血液科就诊", "检验科"),
    "D002": ("肝功能异常", "建议低脂饮食、复查肝功能，戒酒", "检验科"),
    "D003": ("甲状腺结节", "建议甲状腺超声随访，专科评估", "影像科"),
    "D004": ("甲状腺肿", "建议内分泌科就诊，甲功检查", "内科"),
    "D005": ("心电图异常", "建议心内科复查心电图及动态心电", "心电室"),
    "D006": ("胸部DR所见异常", "建议呼吸科就诊，必要时胸部CT", "影像科"),
}
DEPT_DIAG = {
    "检验科": ["D001", "D002"],
    "影像科": ["D003", "D006"],
    "放射科": ["D006", "D003"],
    "心电室": ["D005"],
    "内科": ["D004"],
}
DEFAULT_DIAG = ["D001", "D002"]

FOLLOW_DIAG = {"D003", "D004", "D006"}


def rnd_of(visit_no, salt=""):
    h = hashlib.md5((visit_no + salt).encode("utf-8")).hexdigest()
    return random.Random(int(h[:12], 16))


def fmt(dt):
    return dt.strftime("%Y-%m-%d %H:%M:%S")


def arrow_of(abnormal, raw):
    text = (abnormal or "") + (raw or "")
    if "↑" in text or "偏高" in text or "高" in text:
        return "↑"
    if "↓" in text or "偏低" in text or "低" in text:
        return "↓"
    return ""


def main():
    reset = "--reset" in sys.argv
    conn = pymysql.connect(**DB, autocommit=False)
    cur = conn.cursor(pymysql.cursors.DictCursor)

    cur.execute("SELECT person_id, pe_no, name, sex_flag, age, work_unit, phone, id_card_no, "
                "birthday, exam_date, register_date, person_status, unit_id FROM pe_person WHERE is_deleted=0 ORDER BY pe_no")
    persons = cur.fetchall()
    print("persons:", len(persons))

    cur.execute("SELECT person_id, pe_no, package_name, total_receivable FROM pe_exam_order")
    orders = {r["pe_no"]: r for r in cur.fetchall()}

    cur.execute("SELECT o.pe_no AS visit_no, COUNT(*) AS c FROM pe_order_item i JOIN pe_exam_order o ON o.order_id=i.order_id "
                "WHERE i.discard_flag=0 GROUP BY o.pe_no")
    order_cnt = {r["visit_no"]: r["c"] for r in cur.fetchall()}

    cur.execute("SELECT visit_no, dept_name, item_code, item_name, raw_text, unit, ref_range, abnormal, positive_flag, combo_name "
                "FROM dept_result_record ORDER BY visit_no, id")
    results = {}
    for r in cur.fetchall():
        results.setdefault(r["visit_no"], []).append(r)
    print("visits with results:", len(results))

    if reset:
        cur.execute("DELETE FROM general_positive")
        cur.execute("DELETE FROM general_check_diagnosis")
        cur.execute("DELETE FROM general_report")
        cur.execute("DELETE FROM general_check_record WHERE visit_no LIKE 'TJ%'")
        print("reset done")

    # 分桶：按体检号哈希排序后切分，稳定可重复
    persons.sort(key=lambda p: hashlib.md5(p["pe_no"].encode()).hexdigest())
    buckets = (["pre"] * 500) + (["doc"] * 900) + (["audit"] * 450) + (["passed"] * 120) + (["revoked"] * 30)
    assert len(buckets) == len(persons), (len(buckets), len(persons))

    now = datetime(2026, 12, 20, 10, 30, 0)
    gcr_rows, pos_rows, diag_rows, rep_rows = [], [], [], []
    base_id = 7200000000000000000

    for idx, p in enumerate(persons):
        visit_no = p["pe_no"]
        bucket = buckets[idx]
        rnd = rnd_of(visit_no)
        name = p["name"]
        sex = "男" if p["sex_flag"] == "2" else "女"
        age = p["age"] or rnd.randint(25, 65)
        company = p["work_unit"] or "个人体检"
        exam_date = p["exam_date"] or datetime(2026, 12, 1).date()
        doctor = rnd.choice(DOC_DOCTORS)
        campus = rnd.choice(CAMPUS)
        auditor = rnd.choice(AUDIT_DOCTORS)
        pre_op = rnd.choice(PRE_OPERATORS)

        rs = results.get(visit_no, [])
        abnormal = [r for r in rs if (r["positive_flag"] or "正常") != "正常"]
        total = max(order_cnt.get(visit_no, len(rs)), len(rs))
        done = len(rs)
        miss = max(0, total - done)
        photo_missing = 0
        conflict = 0
        if bucket == "pre":
            if rnd.random() < 0.22:
                miss += rnd.randint(1, 2)
            if rnd.random() < 0.09:
                photo_missing = 1
            if rnd.random() < 0.07:
                conflict = 1
        ai_flag = 1 if (bucket in ("pre", "doc") and rnd.random() < 0.18) else 0

        # 阳性发现
        positives = []
        for r in abnormal[:5]:
            note = "该指标异常，建议结合临床复查"
            if "结节" in (r["item_name"] or ""):
                note = "检出结节，建议专科评估并定期随访"
            positives.append(dict(
                group_name=(r["combo_name"] or r["dept_name"] or "检查")[:120],
                item_code=r["item_code"] or "IT",
                item_name=r["item_name"] or "检查项",
                raw_text=(r["raw_text"] or "")[:120],
                arrow=arrow_of(r["abnormal"], r["raw_text"]),
                ref_range=(r["ref_range"] or "-")[:60],
                unit=(r["unit"] or "")[:30],
                ai_note=note,
            ))
        # 少量补充常见阳性，保证总检工作台有可读内容
        if not positives and bucket in ("doc", "audit", "passed") and rnd.random() < 0.35:
            positives.append(dict(
                group_name="一般检查", item_code="BMI", item_name="体重指数(BMI)",
                raw_text=str(round(rnd.uniform(24.5, 29.8), 1)), arrow="↑",
                ref_range="18.5-23.9", unit="kg/m²",
                ai_note="超重，建议控制饮食并增加有氧运动",
            ))

        # 诊断
        diags = []
        will_write = bucket in ("doc", "audit", "passed", "revoked")
        if will_write and (bucket != "doc" or rnd.random() < 0.72):
            picked = []
            for r in abnormal[:3]:
                for code in DEPT_DIAG.get(r["dept_name"], DEFAULT_DIAG):
                    if code not in picked:
                        picked.append(code)
                        break
            if not picked and positives:
                picked = [rnd.choice(DEFAULT_DIAG)]
            if len(picked) < 2 and rnd.random() < 0.4:
                extra = rnd.choice(list(DIAG))
                if extra not in picked:
                    picked.append(extra)
            for i, code in enumerate(picked[:4]):
                d = DIAG[code]
                diags.append(dict(code=code, name=d[0], suggestion=d[1], dept=d[2], sort=i + 1,
                                  star=rnd.randint(0, 3), source="诊断库" if rnd.random() < 0.8 else "AI补充"))

        follow = 1 if any(d["code"] in FOLLOW_DIAG for d in diags) else 0
        if not follow and bucket in ("audit", "passed") and rnd.random() < 0.12:
            follow = 1

        abn_cnt = len(abnormal)

        # 结论 / 建议
        if abn_cnt == 0 and not positives:
            conclusion = f"本次体检各科检查未见明显异常。{sex}性，{age}岁，一般情况良好，建议保持规律作息与适度运动，1 年后复查。"
            advice = "保持健康生活方式，每年定期体检。"
        else:
            head = f"本次体检共检出异常 {abn_cnt} 项，阳性发现 {len(positives)} 项"
            if diags:
                names = "、".join(d["name"] for d in diags)
                conclusion = f"{head}，主要诊断：{names}。建议结合临床进一步检查与随访。"
            else:
                conclusion = f"{head}，详见报告阳性结果列表，建议结合临床复查。"
            advice = "；".join(dict.fromkeys(d["suggestion"] for d in diags)) if diags else "建议复查异常项目，保持健康生活方式。"
        follow_plan = "3 个月后电话随访复查结果" if follow else ""

        # 状态与时间
        pre_status, general_status = 0, 0
        pre_by = pre_at = None
        pre_note = None
        submitted_at = None
        audit_by = audit_at = None
        audit_reason = None
        revoke_reason = None
        report_status = "draft"

        if bucket == "pre":
            pre_status = 0
            if rnd.random() < 0.12:
                pre_status, pre_note = 2, "放射科胸部DR 缺图，已退回科室补传"
                pre_by, pre_at = pre_op, now - timedelta(hours=rnd.randint(2, 30))
        elif bucket == "doc":
            pre_status = 1
            pre_by, pre_at = pre_op, now - timedelta(hours=rnd.randint(6, 72))
            general_status = 10
            if idx % 30 == 0 and len(diags) > 0:
                audit_reason = "诊断依据不足，请补充甲状腺超声描述后重报"
        elif bucket == "audit":
            pre_status = 1
            pre_by, pre_at = pre_op, now - timedelta(hours=rnd.randint(24, 96))
            general_status = 20
            submitted_at = now - timedelta(hours=rnd.randint(1, 20), minutes=rnd.randint(0, 59))
            report_status = "pending"
        elif bucket == "passed":
            pre_status = 1
            pre_by, pre_at = pre_op, now - timedelta(hours=rnd.randint(48, 120))
            general_status = 30
            submitted_at = now - timedelta(hours=rnd.randint(20, 48))
            audit_by, audit_at = auditor, submitted_at + timedelta(hours=2, minutes=rnd.randint(0, 50))
            report_status = "approved"
        else:  # revoked
            pre_status = 1
            pre_by, pre_at = pre_op, now - timedelta(days=rnd.randint(2, 5))
            general_status = 40 if idx % 2 == 0 else 50
            revoke_reason = "受检人补做幽门螺杆呼气试验，结果未回，暂撤销总检" if general_status == 40 else "科室补录结果后需重新总检"
            submitted_at = now - timedelta(days=1)

        gcr_rows.append(dict(
            id=base_id + idx, visit_no=visit_no, conclusion=conclusion, general_status=general_status,
            pre_status=pre_status, pre_note=pre_note, pre_by=pre_by, pre_at=pre_at,
            miss_count=miss, photo_missing=photo_missing, conflict_count=conflict,
            dept_total=total, dept_done=done, abnormal_count=abn_cnt,
            positive_count=len(positives), diag_count=len(diags), ai_flag=ai_flag, follow_flag=follow,
            audit_by=audit_by, audit_at=audit_at, doctor=doctor, doctor_name=doctor,
            campus_name=campus, submitted_at=submitted_at, audit_reason=audit_reason,
            revoke_reason=revoke_reason,
        ))

        for i, q in enumerate(positives):
            pos_rows.append(dict(
                id=base_id + 4_000_000 + idx * 10 + i, visit_no=visit_no,
                group_name=q["group_name"], item_code=q["item_code"], item_name=q["item_name"],
                raw_text=q["raw_text"], arrow=q["arrow"], ref_range=q["ref_range"], unit=q["unit"],
                ai_note=q["ai_note"], enabled=1, top_flag=1 if i == 0 and rnd.random() < 0.3 else 0,
                nodule_flag=1 if "结节" in q["item_name"] else 0, report_show=1, sort_no=i + 1,
            ))

        for d in diags:
            diag_rows.append(dict(
                id=base_id + 8_000_000 + idx * 10 + d["sort"], visit_no=visit_no, diag_code=d["code"],
                diag_name=d["name"], suggestion=d["suggestion"], dept_name=d["dept"], star=d["star"],
                sort_no=d["sort"], report_flag=1, top_flag=1 if d["sort"] == 1 else 0, bottom_flag=0,
                report_up=0, sync_flag=0, source=d["source"],
            ))

        rows_html = "".join(
            f"<tr><td>{q['group_name']}</td><td>{q['item_name']}</td><td class='v'>{q['raw_text']}{q['arrow']}</td>"
            f"<td>{q['ref_range']}</td><td>{q['unit']}</td></tr>" for q in positives[:8]
        )
        summary_html = (
            f"<div class='rep'><h3>健康体检报告</h3>"
            f"<p class='meta'>{name}｜{sex}｜{age}岁｜体检号 {visit_no}｜{company}｜{exam_date}</p>"
            f"<h4>阳性发现</h4><table><thead><tr><th>组合项目</th><th>指标</th><th>结果</th><th>参考范围</th><th>单位</th></tr></thead>"
            f"<tbody>{rows_html or '<tr><td colspan=\"5\">未见明显异常</td></tr>'}</tbody></table>"
            f"<h4>诊断意见</h4><ol>{''.join(f'<li>{d["name"]}：{d["suggestion"]}</li>' for d in diags) or '<li>未见明显异常</li>'}</ol>"
            f"<h4>总检结论</h4><p>{conclusion}</p><h4>健康建议</h4><p>{advice}</p>"
            f"{'<p class=\"fu\">随访安排：' + follow_plan + '</p>' if follow_plan else ''}"
            f"<p class='sig'>总检医师：{doctor}　审核医师：{auditor if general_status in (20, 30) else '—'}</p></div>"
        )
        rep_rows.append(dict(
            id=base_id + 6_000_000 + idx, visit_no=visit_no,
            report_no=f"BG{str(exam_date).replace('-', '')}{idx + 1:05d}",
            report_status=report_status, conclusion=conclusion, advice=advice,
            follow_plan=follow_plan, summary_html=summary_html,
            abnormal_count=abn_cnt, diag_count=len(diags), version=1,
        ))

    def insert(table, rows, cols):
        sql = f"INSERT INTO {table} ({','.join(cols)}) VALUES ({','.join(['%s'] * len(cols))})"
        data = [[r.get(c) for c in cols] for r in rows]
        for i in range(0, len(data), 500):
            cur.executemany(sql, data[i:i + 500])
        print(table, len(data))

    insert("general_check_record", gcr_rows, [
        "id", "visit_no", "conclusion", "general_status", "pre_status", "pre_note", "pre_by", "pre_at",
        "miss_count", "photo_missing", "conflict_count", "dept_total", "dept_done", "abnormal_count",
        "positive_count", "diag_count", "ai_flag", "follow_flag", "audit_by", "audit_at", "doctor",
        "doctor_name", "campus_name", "submitted_at", "audit_reason", "revoke_reason"])
    insert("general_positive", pos_rows, [
        "id", "visit_no", "group_name", "item_code", "item_name", "raw_text", "arrow", "ref_range",
        "unit", "ai_note", "enabled", "top_flag", "nodule_flag", "report_show", "sort_no"])
    insert("general_check_diagnosis", diag_rows, [
        "id", "visit_no", "diag_code", "diag_name", "suggestion", "dept_name", "star", "sort_no",
        "report_flag", "top_flag", "bottom_flag", "report_up", "sync_flag", "source"])
    insert("general_report", rep_rows, [
        "id", "visit_no", "report_no", "report_status", "conclusion", "advice", "follow_plan",
        "summary_html", "abnormal_count", "diag_count", "version"])

    conn.commit()
    cur.execute("SELECT general_status, COUNT(*) c FROM general_check_record GROUP BY general_status ORDER BY general_status")
    print("status:", cur.fetchall())
    cur.execute("SELECT COUNT(*) c, SUM(positive_count) p FROM general_check_record")
    print("sum:", cur.fetchone())
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
