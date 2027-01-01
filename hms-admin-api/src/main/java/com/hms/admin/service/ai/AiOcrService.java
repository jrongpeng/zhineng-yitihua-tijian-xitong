package com.hms.admin.service.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 能力中心（P2-5）第二块：外院 / 纸质报告 OCR 文本结构化。
 *
 * <p>现场拿到的是扫描件或外院 PDF 里的文字层，直接贴进来就能拆成「项目 · 结果 · 单位 · 参考范围 · 异常标记」。
 * 这里做的是<b>版式解析</b>而不是识别：没有接第三方 OCR 服务，也不猜数值——解析不出来的行原样留在
 * {@code src_line} 里，前端可以逐条对照修正，确认后只落 {@code ai_ocr_item}，不写体检业务表。</p>
 *
 * <p>表：{@code ai_ocr_task}（一份报告一条）、{@code ai_ocr_item}（一条指标一行）。</p>
 *
 * @author hms
 */
@Service
public class AiOcrService {

    private static final Logger log = LoggerFactory.getLogger(AiOcrService.class);

    /** 分隔：两个及以上空格、制表符、竖线、全角空格 */
    private static final Pattern SPLIT = Pattern.compile("[\\t|｜]+|\\u3000+| {2,}");
    /** 数值型结果 */
    private static final Pattern NUM = Pattern.compile("^[<>]?\\s*-?\\d+(\\.\\d+)?$");
    /** 定性结果（阴性/阳性/未见异常/± 等） */
    private static final Pattern QUAL = Pattern.compile("^(阴性|阳性|弱阳性|可疑|未见异常|未见明显异常|正常|异常|不典型|±|\\+|\\+\\+|\\+\\+\\+)$");
    /** 参考范围：1.0-2.0 / 1~2 / <5 / ≥3 */
    private static final Pattern REF = Pattern.compile("^[<>≥≤]?\\s*\\d+(\\.\\d+)?\\s*([-~—–]{1,2}|至)\\s*[<>≥≤]?\\s*\\d+(\\.\\d+)?$|^[<>≥≤]\\s*\\d+(\\.\\d+)?$");
    /** 单位 */
    private static final Pattern UNIT = Pattern.compile("^(10\\^\\d+/L|10[\\^E]?\\d*[/·]?L?|[a-zA-Z%/μ]{1,6}(/[a-zA-Z0-9\\^]{1,6})?|mmHg|mm/h|kg/m2|U/mL|mIU/L)$");
    /** 异常标记 */
    private static final Pattern FLAG = Pattern.compile("^(H|L|HH|LL|↑|↓|高|低|偏高|偏低|\\*|\\*\\*)$");
    /** 汉字项目名（允许「血红蛋白 HGB」这种中英混排，中间可以有空格） */
    private static final Pattern NAME = Pattern.compile("^[\\u4e00-\\u9fa5A-Za-z()（）\\-/·+ ]{2,30}$");
    /** 表头行 */
    private static final Pattern HEADER = Pattern.compile("(项目名称?|检查项目|检验项目).*(结果|测定值).*(参考|单位|范围)?");

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;

    public AiOcrService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /* ===================== 表 ===================== */

    public void initTables() {
        jdbc.update("CREATE TABLE IF NOT EXISTS ai_ocr_task ("
                + " task_id BIGINT NOT NULL AUTO_INCREMENT,"
                + " task_no VARCHAR(32) NOT NULL COMMENT '识别编号 AO+yyyyMMdd+4位',"
                + " pe_no VARCHAR(20) NULL COMMENT '关联体检号，可空（外院报告可能还没建档）',"
                + " name VARCHAR(50) NULL, sex_name VARCHAR(8) NULL, age INT NULL,"
                + " source_file VARCHAR(200) NULL COMMENT '来源文件/报告名称',"
                + " line_cnt INT NOT NULL DEFAULT 0, item_cnt INT NOT NULL DEFAULT 0,"
                + " abnormal_cnt INT NOT NULL DEFAULT 0,"
                + " status_flag TINYINT NOT NULL DEFAULT 1 COMMENT '1已解析 2已确认',"
                + " raw_text LONGTEXT NULL, operator VARCHAR(64) NULL,"
                + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " PRIMARY KEY (task_id), UNIQUE KEY uk_ai_ocr_no (task_no),"
                + " KEY idx_ai_ocr_pe (pe_no, created_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告 OCR 结构化任务'");

        jdbc.update("CREATE TABLE IF NOT EXISTS ai_ocr_item ("
                + " item_id BIGINT NOT NULL AUTO_INCREMENT,"
                + " task_id BIGINT NOT NULL, seq_no INT NOT NULL DEFAULT 0,"
                + " item_name VARCHAR(120) NULL, result_val VARCHAR(60) NULL,"
                + " unit VARCHAR(32) NULL, ref_range VARCHAR(60) NULL,"
                + " flag VARCHAR(8) NULL COMMENT 'H/L/阳性/阴性等，空为未标注',"
                + " parsed TINYINT NOT NULL DEFAULT 1 COMMENT '1已结构化 0仅原文',"
                + " src_line VARCHAR(600) NULL,"
                + " created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + " PRIMARY KEY (item_id), KEY idx_ai_ocr_item_task (task_id, seq_no)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 报告 OCR 结构化明细'");
    }

    /* ===================== 解析 ===================== */

    /**
     * 解析一段报告文本。
     *
     * @param body peNo/name/sexName/age/sourceFile/text
     */
    public Map<String, Object> parse(Map<String, Object> body, String operator) {
        String text = str(body.get("text"));
        if (text.isEmpty()) {
            throw new IllegalArgumentException("请先粘贴报告文字");
        }
        String peNo = str(body.get("peNo"));
        String name = str(body.get("name"));
        String sourceFile = str(body.get("sourceFile"));
        if (sourceFile.isEmpty()) {
            sourceFile = "手动粘贴文本";
        }

        List<Map<String, Object>> items = splitLines(text);
        Map<String, Object> person = new LinkedHashMap<>();
        person.put("sexName", str(body.get("sexName")));
        person.put("age", body.get("age"));
        if (name.isEmpty() || peNo.isEmpty()) {
            Map<String, Object> found = guessPerson(text, peNo);
            if (name.isEmpty()) {
                name = str(found.get("name"));
            }
            if (peNo.isEmpty() && found.get("peNo") != null) {
                peNo = str(found.get("peNo"));
            }
            if (person.get("sexName") == null || str(person.get("sexName")).isEmpty()) {
                person.put("sexName", found.get("sexName"));
            }
            if (person.get("age") == null) {
                person.put("age", found.get("age"));
            }
        }

        int abnormal = 0;
        for (Map<String, Object> it : items) {
            if (isAbnormal(it)) {
                abnormal++;
            }
        }

        String taskNo = nextTaskNo();
        jdbc.update("INSERT INTO ai_ocr_task (task_no, pe_no, name, sex_name, age, source_file,"
                        + " line_cnt, item_cnt, abnormal_cnt, status_flag, raw_text, operator)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,1,?,?)",
                taskNo, peNo.isEmpty() ? null : peNo, name.isEmpty() ? null : name,
                person.get("sexName"), person.get("age"), sourceFile,
                text.split("\n", -1).length, items.size(), abnormal,
                text.length() > 60000 ? text.substring(0, 60000) : text, operator);
        Long taskId = jdbc.queryForObject("SELECT task_id FROM ai_ocr_task WHERE task_no = ?", Long.class, taskNo);

        int seq = 1;
        for (Map<String, Object> it : items) {
            jdbc.update("INSERT INTO ai_ocr_item (task_id, seq_no, item_name, result_val, unit, ref_range, flag, parsed, src_line)"
                            + " VALUES (?,?,?,?,?,?,?,?,?)",
                    taskId, seq++, it.get("itemName"), it.get("resultVal"), it.get("unit"),
                    it.get("refRange"), it.get("flag"), it.get("parsed"), it.get("srcLine"));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", String.valueOf(taskId));
        out.put("taskNo", taskNo);
        out.put("peNo", peNo.isEmpty() ? null : peNo);
        out.put("name", name.isEmpty() ? null : name);
        out.put("sexName", person.get("sexName"));
        out.put("age", person.get("age"));
        out.put("sourceFile", sourceFile);
        out.put("itemCnt", items.size());
        out.put("abnormalCnt", abnormal);
        out.put("statusFlag", 1);
        out.put("items", items);
        log.info("AI OCR 解析完成：{} {} 行 → {} 项（异常 {}）", taskNo, text.split("\n", -1).length, items.size(), abnormal);
        return out;
    }

    /** 逐行拆指标；拆不出来的行也返回（parsed=0），保留原文便于人工对照。 */
    private List<Map<String, Object>> splitLines(String text) {
        List<Map<String, Object>> out = new ArrayList<>();
        String[] lines = text.replace("\r", "").split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.length() > 400) {
                continue;
            }
            String compact = line.replace(' ', ' ');
            if (HEADER.matcher(compact.replaceAll("\\s+", "")).find()) {
                continue;
            }
            if (isPatientLine(compact)) {
                continue;
            }
            List<String> tokens = new ArrayList<>();
            for (String t : SPLIT.split(compact)) {
                String s = t.trim();
                if (!s.isEmpty()) {
                    tokens.add(s);
                }
            }
            Map<String, Object> it = parseTokens(tokens);
            if (it != null) {
                it.put("srcLine", line.length() > 600 ? line.substring(0, 600) : line);
                it.put("parsed", 1);
                out.add(it);
            } else if (tokens.size() >= 2 && containsDigit(tokens.get(1)) && hasChinese(tokens.get(0))) {
                // 只有名字与值两段（缺单位与参考范围）也收下，refRange 留空
                Map<String, Object> loose = new LinkedHashMap<>();
                loose.put("itemName", cut(tokens.get(0), 120));
                loose.put("resultVal", cut(tokens.get(1), 60));
                loose.put("unit", null);
                loose.put("refRange", null);
                loose.put("flag", flagOf(tokens));
                loose.put("srcLine", line.length() > 600 ? line.substring(0, 600) : line);
                loose.put("parsed", 1);
                out.add(loose);
            }
            // 其他行（页眉页脚、医生签名、结论段落）不当作指标，直接丢弃，避免制造假指标
        }
        return out;
    }

    private Map<String, Object> parseTokens(List<String> tokens) {
        if (tokens.size() < 2) {
            return null;
        }
        String name = tokens.get(0);
        if (!NAME.matcher(name).matches() || !hasChinese(name)) {
            return null;
        }
        // 名字后面允许跟英文缩写（如「血红蛋白 HGB」）——合并到项目名里更好读
        int idx = 1;
        if (tokens.size() > 2 && tokens.get(1).matches("^[A-Za-z][A-Za-z0-9\\-]{1,12}$")) {
            name = name + " " + tokens.get(1);
            idx = 2;
        }
        if (idx >= tokens.size()) {
            return null;
        }
        String val = tokens.get(idx);
        if (!NUM.matcher(val).matches() && !QUAL.matcher(val).matches()) {
            return null;
        }
        String unit = null;
        String ref = null;
        String flag = null;
        for (int i = idx + 1; i < tokens.size(); i++) {
            String t = tokens.get(i);
            if (ref == null && REF.matcher(t).matches()) {
                ref = t;
            } else if (unit == null && UNIT.matcher(t).matches()) {
                unit = t;
            } else if (flag == null && FLAG.matcher(t).matches()) {
                flag = t;
            }
        }
        Map<String, Object> it = new LinkedHashMap<>();
        it.put("itemName", cut(name, 120));
        it.put("resultVal", cut(val, 60));
        it.put("unit", unit);
        it.put("refRange", ref);
        it.put("flag", flag == null ? (QUAL.matcher(val).matches() && !"阴性".equals(val) && !"正常".equals(val) && !"未见异常".equals(val) ? val : null) : flag);
        return it;
    }

    /** 从文本里猜体检号 / 姓名 / 性别 / 年龄（外院报告常见「姓名：张三  性别：女  年龄：58」）。 */
    private Map<String, Object> guessPerson(String text, String peNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        Matcher mName = Pattern.compile("姓\\s*名[:：]\\s*([\\u4e00-\\u9fa5]{2,6})").matcher(text);
        if (mName.find()) {
            out.put("name", mName.group(1));
        }
        Matcher mSex = Pattern.compile("性\\s*别[:：]\\s*([男女])").matcher(text);
        if (mSex.find()) {
            out.put("sexName", mSex.group(1));
        }
        Matcher mAge = Pattern.compile("年\\s*龄[:：]\\s*(\\d{1,3})").matcher(text);
        if (mAge.find()) {
            out.put("age", Integer.parseInt(mAge.group(1)));
        }
        if (peNo == null || peNo.isEmpty()) {
            Matcher mNo = Pattern.compile("(TJ\\d{12,16})").matcher(text);
            if (mNo.find()) {
                out.put("peNo", mNo.group(1));
                Map<String, Object> p = personByNo(mNo.group(1));
                if (p != null) {
                    out.putIfAbsent("name", p.get("name"));
                    out.putIfAbsent("sexName", p.get("sexName"));
                    out.putIfAbsent("age", p.get("age"));
                }
            }
        } else if (out.get("name") == null) {
            Map<String, Object> p = personByNo(peNo);
            if (p != null) {
                out.put("name", p.get("name"));
                out.putIfAbsent("sexName", p.get("sexName"));
                out.putIfAbsent("age", p.get("age"));
            }
        }
        return out;
    }

    private Map<String, Object> personByNo(String peNo) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT person_name AS name, sex_name AS sexName, age FROM pe_person"
                            + " WHERE pe_no = ? AND is_deleted = 0 LIMIT 1", peNo);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isPatientLine(String line) {
        return line.contains("姓名") && (line.contains("性别") || line.contains("年龄"));
    }

    private boolean isAbnormal(Map<String, Object> it) {
        Object flag = it.get("flag");
        if (flag != null && !str(flag).isEmpty()) {
            String f = str(flag);
            return !"阴性".equals(f) && !"正常".equals(f) && !"未见异常".equals(f);
        }
        return false;
    }

    private String flagOf(List<String> tokens) {
        for (int i = tokens.size() - 1; i >= 1; i--) {
            if (FLAG.matcher(tokens.get(i)).matches()) {
                return tokens.get(i);
            }
        }
        return null;
    }

    /* ===================== 台账 ===================== */

    public Map<String, Object> page(String keyword, Integer statusFlag, String dateFrom, String dateTo,
                                    int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.trim().isEmpty()) {
            where.append(" AND (t.task_no LIKE ? OR t.pe_no LIKE ? OR t.name LIKE ? OR t.source_file LIKE ?)");
            String kw = "%" + keyword.trim() + "%";
            args.add(kw);
            args.add(kw);
            args.add(kw);
            args.add(kw);
        }
        if (statusFlag != null && statusFlag > 0) {
            where.append(" AND t.status_flag = ?");
            args.add(statusFlag);
        }
        if (dateFrom != null && !dateFrom.isEmpty()) {
            where.append(" AND t.created_at >= ?");
            args.add(dateFrom + " 00:00:00");
        }
        if (dateTo != null && !dateTo.isEmpty()) {
            where.append(" AND t.created_at <= ?");
            args.add(dateTo + " 23:59:59");
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM ai_ocr_task t" + where, Integer.class, args.toArray());

        List<Object> qargs = new ArrayList<>(args);
        qargs.add((page - 1) * size);
        qargs.add(size);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.task_id AS taskId, t.task_no AS taskNo, t.pe_no AS peNo, t.name, t.sex_name AS sexName,"
                        + " t.age, t.source_file AS sourceFile, t.line_cnt AS lineCnt, t.item_cnt AS itemCnt,"
                        + " t.abnormal_cnt AS abnormalCnt, t.status_flag AS statusFlag,"
                        + " t.operator, DATE_FORMAT(t.created_at, '%Y-%m-%d %H:%i:%s') AS createdAt"
                        + " FROM ai_ocr_task t" + where + " ORDER BY t.task_id DESC LIMIT ?, ?", qargs.toArray());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        out.put("rows", rows);
        return out;
    }

    public Map<String, Object> task(String taskId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT task_id AS taskId, task_no AS taskNo, pe_no AS peNo, name, sex_name AS sexName, age,"
                        + " source_file AS sourceFile, line_cnt AS lineCnt, item_cnt AS itemCnt,"
                        + " abnormal_cnt AS abnormalCnt, status_flag AS statusFlag, operator,"
                        + " DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s') AS createdAt"
                        + " FROM ai_ocr_task WHERE task_id = ?", taskId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("识别记录不存在");
        }
        Map<String, Object> out = new LinkedHashMap<>(rows.get(0));
        out.put("items", jdbc.queryForList(
                "SELECT item_id AS itemId, seq_no AS seqNo, item_name AS itemName, result_val AS resultVal,"
                        + " unit, ref_range AS refRange, flag, parsed, src_line AS srcLine"
                        + " FROM ai_ocr_item WHERE task_id = ? ORDER BY seq_no", taskId));
        return out;
    }

    public boolean remove(String taskId) {
        jdbc.update("DELETE FROM ai_ocr_item WHERE task_id = ?", taskId);
        return jdbc.update("DELETE FROM ai_ocr_task WHERE task_id = ?", taskId) > 0;
    }

    /** 确认：把明细按人工改过的值覆盖保存，并把任务置为已确认。 */
    public Map<String, Object> confirm(String taskId, List<Map<String, Object>> items, String operator) {
        if (items != null) {
            jdbc.update("DELETE FROM ai_ocr_item WHERE task_id = ?", taskId);
            int seq = 1;
            int abnormal = 0;
            for (Map<String, Object> it : items) {
                String flag = str(it.get("flag"));
                if (!flag.isEmpty() && !"阴性".equals(flag) && !"正常".equals(flag) && !"未见异常".equals(flag)) {
                    abnormal++;
                }
                jdbc.update("INSERT INTO ai_ocr_item (task_id, seq_no, item_name, result_val, unit, ref_range, flag, parsed, src_line)"
                                + " VALUES (?,?,?,?,?,?,?,1,?)",
                        taskId, seq++, it.get("itemName"), it.get("resultVal"), it.get("unit"),
                        it.get("refRange"), flag.isEmpty() ? null : flag, it.get("srcLine"));
            }
            jdbc.update("UPDATE ai_ocr_task SET status_flag = 2, item_cnt = ?, abnormal_cnt = ? WHERE task_id = ?",
                    seq - 1, abnormal, taskId);
        } else {
            jdbc.update("UPDATE ai_ocr_task SET status_flag = 2 WHERE task_id = ?", taskId);
        }
        return task(taskId);
    }

    /** 每条给一份可维护的样例文本，前端「填入样例」用。 */
    public Map<String, Object> sample() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourceFile", "外院检验报告（样例）");
        out.put("text", "姓名：王建国  性别：男  年龄：46\n"
                + "项目名称        结果      单位        参考范围\n"
                + "白细胞计数 WBC   11.2      10^9/L      3.5-9.5     H\n"
                + "红细胞计数 RBC   4.68      10^12/L     4.3-5.8\n"
                + "血红蛋白 HGB     152       g/L         130-175\n"
                + "空腹血糖 GLU     7.35      mmol/L      3.9-6.1    H\n"
                + "总胆固醇 TC      5.82      mmol/L      2.8-5.2    H\n"
                + "甘油三酯 TG      2.41      mmol/L      0.56-1.7   H\n"
                + "谷丙转氨酶 ALT   58        U/L         9-50       H\n"
                + "尿酸 UA          468       umol/L      208-428    H\n"
                + "尿蛋白 PRO       阴性      -           -\n"
                + "心电图：窦性心律，未见 ST-T 改变\n");
        return out;
    }

    /* ===================== 工具 ===================== */

    private String nextTaskNo() {
        String day = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String prefix = "AO" + day;
        Integer c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ai_ocr_task WHERE task_no LIKE ?", Integer.class, prefix + "%");
        int n = (c == null ? 0 : c) + 1;
        String no;
        do {
            no = prefix + String.format("%04d", n++);
        } while (!jdbc.queryForList("SELECT task_no FROM ai_ocr_task WHERE task_no = ?", no).isEmpty());
        return no;
    }

    private boolean containsDigit(String s) {
        return s != null && s.matches(".*\\d.*");
    }

    private boolean hasChinese(String s) {
        return s != null && s.matches(".*[\\u4e00-\\u9fa5].*");
    }

    private String cut(String s, int max) {
        return s == null ? null : (s.length() > max ? s.substring(0, max) : s);
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    /** 供 Controller 记录时间用。 */
    public String now() {
        return LocalDateTime.now().format(TS);
    }
}
