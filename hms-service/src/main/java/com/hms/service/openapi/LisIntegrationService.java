package com.hms.service.openapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.enums.AbnormalFlag;
import com.hms.common.util.SnowflakeIdWorker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LIS / PACS 对接核心服务：外部编码映射解析、结果落库、失败补偿队列。
 *
 * <p>设计口径：
 * <ul>
 *   <li>外部报文用「体检号 + 外部项目编码」表达，落库前按 pe_api_item_map 解析成体检项目编码；</li>
 *   <li>映射缺失时回退「外部编码 == 体检项目编码」直配，仍不命中则入补偿队列，绝不静默丢结果；</li>
 *   <li>幂等按 visit_id（= pe_person.person_id）+ item_id（= pe_exam_item.id）覆盖写。</li>
 * </ul>
 *
 * @author hms
 */
@Slf4j
@Service
public class LisIntegrationService {

    private final JdbcTemplate jdbc;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();
    private final ObjectMapper mapper = new ObjectMapper();

    /** 总院区（exam_result.campus_id 非空，对接报文不携带院区时按总院落库）。 */
    private static final long DEFAULT_CAMPUS_ID = 1000000000000000002L;

    /**
     * 构造服务。
     */
    public LisIntegrationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ 映射

    /**
     * 映射分页。
     */
    public List<Map<String, Object>> pageMaps(String keyword, String systemCode, int page, int size, long[] total) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (systemCode != null && !systemCode.isBlank()) {
            where.append(" AND m.system_code = ? ");
            args.add(systemCode);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (m.out_code LIKE ? OR m.out_name LIKE ? OR m.item_code LIKE ? OR m.item_name LIKE ?) ");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long cnt = jdbc.queryForObject("SELECT COUNT(*) FROM pe_api_item_map m " + where, Long.class, args.toArray());
        total[0] = cnt == null ? 0 : cnt;
        args.add(size);
        args.add((page - 1) * size);
        return jdbc.queryForList("SELECT m.* FROM pe_api_item_map m " + where
                + " ORDER BY m.system_code, m.out_code LIMIT ? OFFSET ?", args.toArray());
    }

    /**
     * 新增/更新映射（同一系统下外部编码唯一）。
     */
    public Long saveMap(Map<String, Object> body) {
        String systemCode = str(body.get("systemCode"), "LIS");
        String outCode = str(body.get("outCode"), null);
        String itemCode = str(body.get("itemCode"), null);
        if (outCode == null || itemCode == null) {
            throw new IllegalArgumentException("外部编码与体检项目编码都必填");
        }
        Map<String, Object> item = findItem(itemCode);
        if (item == null) {
            throw new IllegalArgumentException("体检项目不存在：" + itemCode);
        }
        Long id = body.get("id") == null || String.valueOf(body.get("id")).isBlank()
                ? idWorker.nextId() : Long.parseLong(String.valueOf(body.get("id")));
        Integer resultType = body.get("resultType") == null || String.valueOf(body.get("resultType")).isBlank()
                ? null : Integer.parseInt(String.valueOf(body.get("resultType")));
        Integer enabled = body.get("enabled") == null ? 1 : Integer.parseInt(String.valueOf(body.get("enabled")));
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_api_item_map WHERE system_code=? AND out_code=? AND id<>?",
                Integer.class, systemCode, outCode, id);
        if (dup != null && dup > 0) {
            throw new IllegalArgumentException("同一系统下外部编码已存在：" + outCode);
        }
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM pe_api_item_map WHERE id=?", Integer.class, id);
        if (exists != null && exists > 0) {
            jdbc.update("UPDATE pe_api_item_map SET system_code=?, out_code=?, out_name=?, item_code=?, item_name=?,"
                            + " result_type=?, unit=?, ref_range=?, enabled=?, remark=? WHERE id=?",
                    systemCode, outCode, str(body.get("outName"), null), itemCode, item.get("item_name"),
                    resultType, str(body.get("unit"), null), str(body.get("refRange"), null), enabled,
                    str(body.get("remark"), null), id);
        } else {
            jdbc.update("INSERT INTO pe_api_item_map (id, system_code, out_code, out_name, item_code, item_name,"
                            + " result_type, unit, ref_range, enabled, remark, created_at, updated_at)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,NOW(),NOW())",
                    id, systemCode, outCode, str(body.get("outName"), null), itemCode, item.get("item_name"),
                    resultType, str(body.get("unit"), null), str(body.get("refRange"), null), enabled,
                    str(body.get("remark"), null));
        }
        return id;
    }

    /**
     * 删除映射。
     */
    public void deleteMap(Long id) {
        jdbc.update("DELETE FROM pe_api_item_map WHERE id=?", id);
    }

    /**
     * 自动匹配：外部编码与体检项目编码相同 → 直接建映射；外部名称与项目名称完全相同 → 也建映射。
     *
     * @return 本次新建条数
     */
    public int autoMatch(String systemCode) {
        String sys = systemCode == null || systemCode.isBlank() ? "LIS" : systemCode;
        List<Map<String, Object>> hits = jdbc.queryForList(
                "SELECT i.id, i.item_code, i.item_name, i.result_type, i.unit, i.ref_range FROM pe_exam_item i"
                        + " WHERE IFNULL(i.status_flag,1)=1 AND NOT EXISTS ("
                        + "   SELECT 1 FROM pe_api_item_map m WHERE m.system_code=? AND m.out_code=i.item_code)"
                        + " LIMIT 500", sys);
        int n = 0;
        for (Map<String, Object> h : hits) {
            jdbc.update("INSERT INTO pe_api_item_map (id, system_code, out_code, out_name, item_code, item_name,"
                            + " result_type, unit, ref_range, enabled, remark, created_at, updated_at)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,1,'自动匹配',NOW(),NOW())",
                    idWorker.nextId(), sys, h.get("item_code"), h.get("item_name"), h.get("item_code"),
                    h.get("item_name"), h.get("result_type"), h.get("unit"), h.get("ref_range"));
            n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ 回传

    /**
     * 接收外部结果报文（单条或批量）。
     *
     * @return {success: 成功条数, failed: [{outCode, reason}], unknownVisit: 未知体检号条数}
     */
    public Map<String, Object> receiveResults(String systemCode, Long institutionId, String body) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        int success = 0;
        int unknownVisit = 0;
        JsonNode root;
        try {
            root = mapper.readTree(body == null ? "null" : body);
        } catch (Exception e) {
            throw new IllegalArgumentException("报文不是合法 JSON：" + e.getMessage());
        }
        if (root == null || root.isNull()) {
            throw new IllegalArgumentException("报文为空");
        }
        List<JsonNode> batches = new ArrayList<>();
        if (root.isArray()) {
            root.forEach(batches::add);
        } else {
            batches.add(root);
        }
        for (JsonNode node : batches) {
            String visitNo = text(node, "visitNo", "peNo", "visit_no", "pe_no");
            JsonNode items = node.has("items") ? node.get("items") : null;
            List<JsonNode> itemNodes = new ArrayList<>();
            if (items != null && items.isArray()) {
                items.forEach(itemNodes::add);
            } else if (node.has("outItemCode") || node.has("itemCode")) {
                itemNodes.add(node);
            }
            if (visitNo == null) {
                failed.add(fail(null, "缺少体检号 visitNo"));
                continue;
            }
            Map<String, Object> person = findPerson(visitNo);
            if (person == null) {
                unknownVisit++;
                for (JsonNode itemNode : itemNodes) {
                    String outCode = outCodeOf(itemNode);
                    failed.add(fail(outCode, "体检号不存在：" + visitNo));
                    enqueue("LIS_RESULT", systemCode, institutionId, idKey(visitNo, outCode, text(itemNode, "resultTime")),
                            wrapPayload(visitNo, itemNode), "体检号不存在：" + visitNo);
                }
                continue;
            }
            Long visitId = ((Number) person.get("person_id")).longValue();
            for (JsonNode itemNode : itemNodes) {
                String outCode = outCodeOf(itemNode);
                String raw = text(itemNode, "rawText", "value", "result", "raw_text");
                String key = idKey(visitNo, outCode, text(itemNode, "resultTime"));
                try {
                    saveOne(systemCode, institutionId, person, visitId, itemNode, outCode, raw);
                    success++;
                } catch (Exception e) {
                    failed.add(fail(outCode, e.getMessage()));
                    enqueue("LIS_RESULT", systemCode, institutionId, key, wrapPayload(visitNo, itemNode),
                            e.getMessage());
                }
            }
        }
        result.put("success", success);
        result.put("failed", failed);
        result.put("unknownVisit", unknownVisit);
        return result;
    }

    /**
     * 单条结果落库（幂等覆盖）。
     */
    private void saveOne(String systemCode, Long institutionId, Map<String, Object> person, Long visitId,
                         JsonNode node, String outCode, String raw) {
        if (outCode == null) {
            throw new IllegalArgumentException("缺少外部项目编码 outItemCode");
        }
        Map<String, Object> mapped = resolve(systemCode, outCode);
        if (mapped == null) {
            throw new IllegalArgumentException("外部项目编码未映射：" + outCode);
        }
        Map<String, Object> item = findItem(String.valueOf(mapped.get("item_code")));
        if (item == null) {
            throw new IllegalArgumentException("映射到的体检项目不存在：" + mapped.get("item_code"));
        }
        Long itemId = ((Number) item.get("id")).longValue();
        Integer resultType = intOf(mapped.get("result_type"), intOf(item.get("result_type"), 3));
        String unit = mapped.get("unit") == null ? str(item.get("unit"), null) : String.valueOf(mapped.get("unit"));
        String refRange = mapped.get("ref_range") == null
                ? str(item.get("ref_range"), null) : String.valueOf(mapped.get("ref_range"));

        BigDecimal valueDecimal = numeric(raw);
        String valueText = raw;
        AbnormalFlag flag = judgeAbnormal(item, valueDecimal, raw, resultType);
        int parseStatus = (resultType == 1 && valueDecimal == null) ? 2 : 1;

        String orderItem = text(node, "orderItemId", "order_item_id");
        Long orderItemId = orderItem == null ? 0L : Long.parseLong(orderItem.replaceAll("\\D", ""));
        String resultTimeText = text(node, "resultTime", "result_time");
        LocalDateTime resultTime = resultTimeText == null ? LocalDateTime.now()
                : LocalDateTime.parse(resultTimeText.replace(" ", "T"));

        Map<String, Object> exist = null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id FROM exam_result WHERE visit_id=? AND item_id=? LIMIT 1", visitId, itemId);
        if (!rows.isEmpty()) {
            exist = rows.get(0);
        }
        if (exist == null) {
            jdbc.update("INSERT INTO exam_result (id, institution_id, campus_id, visit_id, order_item_id, item_id,"
                            + " item_code, item_name, result_type, raw_text, operator_type, value_decimal, value_high,"
                            + " value_text, unit, std_value, ref_range, abnormal_flag, parse_status, parse_version,"
                            + " source_type, device_no, performer_id, result_time, report_text, created_at, updated_at)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(),NOW())",
                    idWorker.nextId(), institutionId, DEFAULT_CAMPUS_ID, visitId, orderItemId, itemId,
                    item.get("item_code"), item.get("item_name"), resultType, raw, null, valueDecimal, null,
                    valueText, unit, valueDecimal, refRange, flag.getCode(), parseStatus, "V1.0",
                    1, text(node, "deviceNo"), null, resultTime, text(node, "reportText", "report_text"));
        } else {
            jdbc.update("UPDATE exam_result SET raw_text=?, value_decimal=?, value_text=?, unit=?, std_value=?,"
                            + " ref_range=?, abnormal_flag=?, parse_status=?, source_type=1, result_time=?,"
                            + " report_text=?, updated_at=NOW() WHERE id=?",
                    raw, valueDecimal, valueText, unit, valueDecimal, refRange, flag.getCode(), parseStatus,
                    resultTime, text(node, "reportText", "report_text"), exist.get("id"));
        }
    }

    /**
     * 外部编码解析：先查映射，再回退同名项目编码。
     */
    public Map<String, Object> resolve(String systemCode, String outCode) {
        if (outCode == null) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT item_code, result_type, unit, ref_range FROM pe_api_item_map"
                        + " WHERE system_code=? AND out_code=? AND enabled=1 LIMIT 1", systemCode, outCode);
        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        List<Map<String, Object>> direct = jdbc.queryForList(
                "SELECT item_code, result_type, unit, ref_range FROM pe_exam_item WHERE item_code=? LIMIT 1", outCode);
        return direct.isEmpty() ? null : direct.get(0);
    }

    /**
     * 按体检号查人员（pe_person）。
     */
    public Map<String, Object> findPerson(String visitNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT person_id, pe_no, name, sex_flag, age, work_unit FROM pe_person"
                        + " WHERE pe_no=? AND IFNULL(is_deleted,0)=0 LIMIT 1", visitNo);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 按编码或 ID 查体检项目。
     *
     * <p>编码本身可能是纯数字（如 000080），因此不能按「全数字即ID」判断：
     * 先按 item_code 精确匹配，未命中且形如雪花ID（15 位以上数字）时再按 id 回退。</p>
     */
    public Map<String, Object> findItem(String codeOrId) {
        if (codeOrId == null) {
            return null;
        }
        String sql = "SELECT id, item_code, item_name, result_type, unit, ref_range, ref_low, ref_high, dept_name"
                + " FROM pe_exam_item WHERE ";
        List<Map<String, Object>> rows = jdbc.queryForList(sql + "item_code=? LIMIT 1", codeOrId);
        if (rows.isEmpty() && codeOrId.matches("\\d{15,}")) {
            rows = jdbc.queryForList(sql + "id=? LIMIT 1", Long.parseLong(codeOrId));
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 参考范围判定：数值型比 ref_low/ref_high，文本型带 + / 阳性 / 检出等标记算阳性。
     */
    private AbnormalFlag judgeAbnormal(Map<String, Object> item, BigDecimal value, String raw, Integer resultType) {
        if (raw == null || raw.isBlank()) {
            return AbnormalFlag.NORMAL;
        }
        if (resultType != null && resultType == 1 && value != null) {
            BigDecimal low = dec(item.get("ref_low"));
            BigDecimal high = dec(item.get("ref_high"));
            if (high != null && value.compareTo(high) > 0) {
                return AbnormalFlag.HIGH;
            }
            if (low != null && value.compareTo(low) < 0) {
                return AbnormalFlag.LOW;
            }
            return AbnormalFlag.NORMAL;
        }
        String t = raw.trim();
        if (t.contains("危急")) {
            return AbnormalFlag.CRITICAL;
        }
        if (t.startsWith("+") || t.contains("阳性") || t.contains("检出") || "POS".equalsIgnoreCase(t)
                || "REACTIVE".equalsIgnoreCase(t)) {
            return AbnormalFlag.POSITIVE;
        }
        return AbnormalFlag.NORMAL;
    }

    // ------------------------------------------------------------------ 补偿

    /**
     * 入补偿队列（同一幂等键只保留一条待重试）。
     */
    public void enqueue(String apiCode, String systemCode, Long institutionId, String idempotentKey,
                        String payload, String failReason) {
        try {
            String key = idempotentKey == null ? String.valueOf(idWorker.nextId()) : idempotentKey;
            Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_api_retry_task"
                    + " WHERE api_code=? AND idempotent_key=? AND status=0", Integer.class, apiCode, key);
            if (dup != null && dup > 0) {
                jdbc.update("UPDATE pe_api_retry_task SET fail_reason=?, updated_at=NOW()"
                        + " WHERE api_code=? AND idempotent_key=? AND status=0", cut(failReason), apiCode, key);
                return;
            }
            jdbc.update("INSERT INTO pe_api_retry_task (id, api_code, system_code, idempotent_key, institution_id,"
                            + " payload, fail_reason, retry_count, max_retry, status, next_retry_at, created_at, updated_at)"
                            + " VALUES (?,?,?,?,?,?,?,0,5,0,DATE_ADD(NOW(), INTERVAL 1 MINUTE),NOW(),NOW())",
                    idWorker.nextId(), apiCode, systemCode, key, institutionId == null ? 0L : institutionId,
                    cut(payload), cut(failReason));
        } catch (Exception e) {
            log.warn("入补偿队列失败 api={} key={}: {}", apiCode, idempotentKey, e.getMessage());
        }
    }

    /**
     * 补偿任务分页。
     */
    public List<Map<String, Object>> pageRetry(String status, String keyword, int page, int size, long[] total) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.append(" AND status=? ");
            args.add(Integer.parseInt(status));
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (idempotent_key LIKE ? OR fail_reason LIKE ?) ");
            args.add("%" + keyword.trim() + "%");
            args.add("%" + keyword.trim() + "%");
        }
        Long cnt = jdbc.queryForObject("SELECT COUNT(*) FROM pe_api_retry_task " + where, Long.class, args.toArray());
        total[0] = cnt == null ? 0 : cnt;
        args.add(size);
        args.add((page - 1) * size);
        return jdbc.queryForList("SELECT * FROM pe_api_retry_task " + where
                + " ORDER BY created_at DESC LIMIT ? OFFSET ?", args.toArray());
    }

    /**
     * 重试一条：重放报文，成功置 1、失败累加次数（超过 max_retry 置 2 放弃）。
     */
    public Map<String, Object> retryOne(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM pe_api_retry_task WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("补偿任务不存在");
        }
        Map<String, Object> task = rows.get(0);
        String apiCode = String.valueOf(task.get("api_code"));
        String systemCode = task.get("system_code") == null ? "LIS" : String.valueOf(task.get("system_code"));
        Long institutionId = task.get("institution_id") == null ? 0L : ((Number) task.get("institution_id")).longValue();
        String payload = String.valueOf(task.get("payload"));
        int retryCount = task.get("retry_count") == null ? 0 : ((Number) task.get("retry_count")).intValue();
        int maxRetry = task.get("max_retry") == null ? 5 : ((Number) task.get("max_retry")).intValue();
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            // 单条重放：把补偿报文还原成「体检号 + 单条项目」再走统一回传入口
            String body = "{\"visitNo\":\"" + visitNoOf(payload) + "\",\"items\":[" + itemOf(payload) + "]}";
            Map<String, Object> r = receiveResults(systemCode, institutionId, body);
            int success = ((Number) r.get("success")).intValue();
            if (success > 0) {
                jdbc.update("UPDATE pe_api_retry_task SET status=1, retry_count=?, fail_reason='重试成功',"
                        + " updated_at=NOW() WHERE id=?", retryCount + 1, id);
                out.put("ok", true);
                out.put("message", "重试成功");
            } else {
                int next = retryCount + 1;
                int status = next >= maxRetry ? 2 : 0;
                jdbc.update("UPDATE pe_api_retry_task SET retry_count=?, status=?, fail_reason=?,"
                                + " next_retry_at=DATE_ADD(NOW(), INTERVAL 5 MINUTE), updated_at=NOW() WHERE id=?",
                        next, status, cut(String.valueOf(r.get("failed"))), id);
                out.put("ok", false);
                out.put("message", status == 2 ? "已达最大重试次数，已置为放弃" : "重试仍失败");
            }
        } catch (Exception e) {
            int next = retryCount + 1;
            int status = next >= maxRetry ? 2 : 0;
            jdbc.update("UPDATE pe_api_retry_task SET retry_count=?, status=?, fail_reason=?, updated_at=NOW() WHERE id=?",
                    next, status, cut(e.getMessage()), id);
            out.put("ok", false);
            out.put("message", e.getMessage());
        }
        return out;
    }

    /**
     * 放弃一条（人工忽略）。
     */
    public void ignore(Long id) {
        jdbc.update("UPDATE pe_api_retry_task SET status=2, fail_reason=CONCAT(IFNULL(fail_reason,''),' / 人工忽略'),"
                + " updated_at=NOW() WHERE id=?", id);
    }

    // ------------------------------------------------------------------ 日志与看板

    /**
     * 报文日志分页。
     */
    public List<Map<String, Object>> pageLogs(String apiCode, String keyword, int page, int size, long[] total) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (apiCode != null && !apiCode.isBlank()) {
            where.append(" AND api_code=? ");
            args.add(apiCode);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (request_body LIKE ? OR response_body LIKE ? OR trace_id LIKE ?) ");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long cnt = jdbc.queryForObject("SELECT COUNT(*) FROM api_receive_log " + where, Long.class, args.toArray());
        total[0] = cnt == null ? 0 : cnt;
        args.add(size);
        args.add((page - 1) * size);
        return jdbc.queryForList("SELECT id, institution_id, api_code, cost_ms, result, trace_id, created_at,"
                + " LEFT(IFNULL(request_body,''), 300) AS request_preview FROM api_receive_log " + where
                + " ORDER BY created_at DESC LIMIT ? OFFSET ?", args.toArray());
    }

    /**
     * 日志详情（含完整报文）。
     */
    public Map<String, Object> logDetail(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM api_receive_log WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("报文日志不存在");
        }
        return rows.get(0);
    }

    /**
     * 接口对接看板。
     */
    public Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("maps", count("SELECT COUNT(*) FROM pe_api_item_map"));
        m.put("lisMaps", count("SELECT COUNT(*) FROM pe_api_item_map WHERE system_code='LIS'"));
        m.put("pacsMaps", count("SELECT COUNT(*) FROM pe_api_item_map WHERE system_code='PACS'"));
        m.put("items", count("SELECT COUNT(*) FROM pe_exam_item WHERE IFNULL(status_flag,1)=1"));
        m.put("unmapped", mappedGap());
        m.put("todayLogs", count("SELECT COUNT(*) FROM api_receive_log WHERE DATE(created_at)=CURDATE()"));
        m.put("todayFail", count("SELECT COUNT(*) FROM api_receive_log WHERE DATE(created_at)=CURDATE() AND result=0"));
        m.put("pendingRetry", count("SELECT COUNT(*) FROM pe_api_retry_task WHERE status=0"));
        m.put("gaveUp", count("SELECT COUNT(*) FROM pe_api_retry_task WHERE status=2"));
        m.put("appKeys", count("SELECT COUNT(*) FROM sys_app_key WHERE status=1"));
        m.put("todayResults", count("SELECT COUNT(*) FROM exam_result WHERE DATE(created_at)=CURDATE()"));
        return m;
    }

    /**
     * 有结果需求但没配外部映射的项目数（估算对接缺口）。
     */
    private int mappedGap() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_item i WHERE IFNULL(i.status_flag,1)=1"
                + " AND NOT EXISTS (SELECT 1 FROM pe_api_item_map m WHERE m.item_code=i.item_code)", Integer.class);
        return n == null ? 0 : n;
    }

    private int count(String sql) {
        Integer n = jdbc.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------ 工具

    private static String outCodeOf(JsonNode node) {
        return text(node, "outItemCode", "out_item_code", "itemCode", "item_code", "outCode");
    }

    private static String idKey(String visitNo, String outCode, String resultTime) {
        return visitNo + "|" + (outCode == null ? "-" : outCode) + "|" + (resultTime == null ? "-" : resultTime);
    }

    private static String visitNoOf(String payload) {
        try {
            JsonNode n = new ObjectMapper().readTree(payload);
            String v = text(n, "visitNo", "peNo", "visit_no", "pe_no");
            if (v != null) {
                return v;
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 补偿报文里的单条项目对象（兼容早期只存项目对象的旧数据）。
     */
    private static String itemOf(String payload) {
        try {
            JsonNode n = new ObjectMapper().readTree(payload);
            if (n != null && n.hasNonNull("item")) {
                return n.get("item").toString();
            }
        } catch (Exception e) {
            log.debug("补偿报文解析失败: {}", e.getMessage());
        }
        return payload;
    }

    /**
     * 补偿报文落库格式：{visitNo, item}，便于重试时还原外层体检号。
     */
    private static String wrapPayload(String visitNo, JsonNode item) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("visitNo", visitNo);
        m.put("item", item);
        try {
            return new ObjectMapper().writeValueAsString(m);
        } catch (Exception e) {
            return item.toString();
        }
    }

    private static Map<String, Object> fail(String outCode, String reason) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("outCode", outCode);
        f.put("reason", reason);
        return f;
    }

    private static String text(JsonNode node, String... keys) {
        for (String k : keys) {
            if (node.hasNonNull(k)) {
                return node.get(k).asText();
            }
        }
        return null;
    }

    private static String str(Object v, String def) {
        if (v == null) {
            return def;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? def : s;
    }

    private static Integer intOf(Object v, Integer def) {
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static Long longOf(Object v) {
        if (v == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static BigDecimal dec(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal numeric(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().replaceAll("[^.\\-0-9]", "");
        if (s.isEmpty() || "-".equals(s) || ".".equals(s)) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String cut(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 900 ? s.substring(0, 900) : s;
    }
}
