package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Statement;
import java.util.*;

/**
 * 主数据「体检项目」行内结果模板维护。
 *
 * <p>数据落在 dept_result_template，科室录结果第二列下拉框直接读取本表，
 * 因此在这里维护后立即对录入界面生效。仅操作 item_code=当前项目 的专有模板，
 * 通用模板（item_code 为空）不在此处修改，避免误改全局结果。</p>
 */
@RestController
@RequestMapping("/admin/v2/md/result-template")
@Tag(name = "主数据·体检项目结果模板", description = "行内展开模板的增删改查")
public class ResultTemplateController {

    private static final Logger log = LoggerFactory.getLogger(ResultTemplateController.class);

    private final JdbcTemplate jdbc;

    public ResultTemplateController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String s(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    /** 已有库幂等补列：模板名称 / 异常等级（正常/A/B/C/D），并回填历史数据。 */
    @PostConstruct
    public void ensureColumns() {
        try {
            addColumnIfMissing("template_name",
                    "ALTER TABLE dept_result_template ADD COLUMN template_name VARCHAR(128) DEFAULT NULL COMMENT '模板名称' AFTER item_name");
            addColumnIfMissing("abnormal_level",
                    "ALTER TABLE dept_result_template ADD COLUMN abnormal_level VARCHAR(4) DEFAULT '正常' COMMENT '异常等级：正常/A/B/C/D' AFTER positive_flag");
            jdbc.execute("UPDATE dept_result_template SET template_name=template_text WHERE template_name IS NULL OR template_name=''");
            jdbc.execute("UPDATE dept_result_template SET abnormal_level=positive_flag WHERE abnormal_level IS NULL OR abnormal_level=''");
            log.info("[RESULT-TPL] 名称/异常等级字段就绪");
        } catch (Exception e) {
            log.warn("[RESULT-TPL] 补列跳过（表可能尚未创建）: {}", e.getMessage());
        }
    }

    private void addColumnIfMissing(String column, String ddl) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='dept_result_template' AND COLUMN_NAME=?",
                Integer.class, column);
        if (n == null || n == 0) jdbc.execute(ddl);
    }

    /** 查询某项目下的结果模板（支持文本/拼音关键字，含停用项）。 */
    @GetMapping("/list")
    @Operation(summary = "按项目编码查询结果模板")
    public R<Map<String, Object>> list(@RequestParam String itemCode,
                                       @RequestParam(required = false) String keyword) {
        StringBuilder sql = new StringBuilder("SELECT template_code, item_code, item_name, template_name, template_text, "
                + "pinyin_code, dept_name, result_type, positive_flag, abnormal_level, status_flag, sort_no, created_at "
                + "FROM dept_result_template WHERE item_code=? ");
        List<Object> args = new ArrayList<>();
        args.add(s(itemCode));
        String k = s(keyword);
        if (!k.isEmpty()) {
            sql.append("AND (template_name LIKE ? OR template_text LIKE ? OR pinyin_code LIKE ? OR dept_name LIKE ?) ");
            String like = "%" + k + "%";
            args.add(like); args.add(like); args.add(like); args.add(like);
        }
        sql.append("ORDER BY sort_no, id LIMIT 500");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            rows.add(map(r));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", rows.size());
        out.put("records", rows);
        return R.ok(out);
    }

    /** 新增或修改模板：有 templateCode 则更新，否则生成编码后插入。 */
    @PostMapping("/save")
    @Transactional(rollbackFor = Exception.class)
    @Operation(summary = "保存结果模板（新增/修改）")
    public R<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        String templateCode = s(body.get("templateCode"));
        String itemCode = s(body.get("itemCode"));
        String text = s(body.get("templateText"));
        if (text.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "结果文本不能为空");

        try {
            if (itemCode.isEmpty() && templateCode.isEmpty()) {
                return R.fail(BizCode.PARAM_ERROR, "缺少项目编码");
            }
            String pinyin = s(body.get("pinyinCode"));
            String dept = s(body.get("deptName"));
            String resultType = s(body.get("resultType"));
            String name = s(body.get("templateName"));
            if (name.isEmpty()) name = text;
            String level = s(body.get("abnormalLevel"));
            if (level.isEmpty()) level = s(body.get("positiveFlag"));
            if (level.isEmpty()) level = "正常";
            // 异常等级与科室录结果建议阳性标志保持一致
            String positive = level;
            int sortNo = number(body.get("sortNo"), 10);
            int status = number(body.get("statusFlag"), 1) == 0 ? 0 : 1;

            if (!templateCode.isEmpty()) {
                Integer exists = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM dept_result_template WHERE template_code=?", Integer.class, templateCode);
                if (exists == null || exists == 0) return R.fail(BizCode.PARAM_ERROR, "模板不存在或已被删除");
                jdbc.update("UPDATE dept_result_template SET template_name=?, template_text=?, pinyin_code=?, dept_name=?, "
                                + "result_type=?, positive_flag=?, abnormal_level=?, sort_no=?, status_flag=? WHERE template_code=?",
                        name, text, pinyin, dept, resultType, positive, level, sortNo, status, templateCode);
                log.info("[RESULT-TPL] 更新模板 {} / {} → {}", templateCode, itemCode, text);
                return R.ok(Collections.singletonMap("templateCode", templateCode));
            }

            if (itemCode.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少项目编码");
            // 项目名称允许编辑面板为空时从主表补齐
            String itemName = s(body.get("itemName"));
            if (itemName.isEmpty()) {
                itemName = jdbc.queryForObject("SELECT IFNULL(item_name,'') FROM pe_exam_item WHERE item_code=?",
                        String.class, itemCode);
                if (itemName == null) return R.fail(BizCode.PARAM_ERROR, "项目不存在：" + itemCode);
            }
            String code = generateCode(itemCode);
            jdbc.update("INSERT INTO dept_result_template (template_code, item_code, item_name, template_name, template_text, "
                            + "pinyin_code, dept_name, result_type, positive_flag, abnormal_level, status_flag, sort_no, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,NOW())",
                    code, itemCode, itemName, name, text, pinyin, dept, resultType, positive, level, status, sortNo);
            log.info("[RESULT-TPL] 新增模板 {} / {} → {}", code, itemCode, text);
            return R.ok(Collections.singletonMap("templateCode", code));
        } catch (Exception e) {
            log.warn("[RESULT-TPL] 保存失败: {}", e.getMessage());
            return R.fail(BizCode.SYSTEM_ERROR, "保存失败：" + e.getMessage());
        }
    }

    /** 启用 / 停用模板，保留历史数据。 */
    @PostMapping("/status")
    @Operation(summary = "启停结果模板")
    public R<Void> status(@RequestBody Map<String, Object> body) {
        String code = s(body.get("templateCode"));
        int flag = number(body.get("statusFlag"), 1) == 0 ? 0 : 1;
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少模板编码");
        try {
            jdbc.update("UPDATE dept_result_template SET status_flag=? WHERE template_code=?", flag, code);
            log.info("[RESULT-TPL] {} 模板 {}", flag == 1 ? "启用" : "停用", code);
            return R.ok();
        } catch (Exception e) {
            return R.fail(BizCode.SYSTEM_ERROR, "操作失败：" + e.getMessage());
        }
    }

    /** 物理删除模板（仅项目专有模板，通用模板编码不以此前缀开头时也可删，需前端确认）。 */
    @PostMapping("/delete")
    @Operation(summary = "删除结果模板")
    public R<Void> delete(@RequestBody Map<String, Object> body) {
        String code = s(body.get("templateCode"));
        if (code.isEmpty()) return R.fail(BizCode.PARAM_ERROR, "缺少模板编码");
        try {
            jdbc.update("DELETE FROM dept_result_template WHERE template_code=?", code);
            log.info("[RESULT-TPL] 删除模板 {}", code);
            return R.ok();
        } catch (Exception e) {
            return R.fail(BizCode.SYSTEM_ERROR, "删除失败：" + e.getMessage());
        }
    }

    private static int number(Object v, int def) {
        if (v == null || s(v).isEmpty()) return def;
        try { return Integer.parseInt(s(v)); } catch (Exception e) { return def; }
    }

    private synchronized String generateCode(String itemCode) {
        for (int i = 0; i < 100; i++) {
            long n;
            try {
                KeyHolder kh = new GeneratedKeyHolder();
                jdbc.update(con -> con.prepareStatement("INSERT INTO sys_code_seq (created_at) VALUES (NOW())",
                        Statement.RETURN_GENERATED_KEYS), kh);
                Number key = kh.getKey();
                n = key == null ? System.nanoTime() : key.longValue();
            } catch (Exception e) {
                n = System.nanoTime();
            }
            String code = "MB" + itemCode + String.format("%06d", Math.floorMod(n, 1_000_000L));
            if (code.length() > 32) code = code.substring(0, 32);
            Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM dept_result_template WHERE template_code=?",
                    Integer.class, code);
            if (c == null || c == 0) return code;
        }
        throw new IllegalStateException("模板编码生成失败");
    }

    private static Map<String, Object> map(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateCode", s(r.get("template_code")));
        out.put("itemCode", s(r.get("item_code")));
        out.put("itemName", s(r.get("item_name")));
        out.put("templateName", s(r.get("template_name")));
        out.put("templateText", s(r.get("template_text")));
        out.put("pinyinCode", s(r.get("pinyin_code")));
        out.put("deptName", s(r.get("dept_name")));
        out.put("resultType", s(r.get("result_type")));
        out.put("positiveFlag", s(r.get("positive_flag")));
        out.put("abnormalLevel", s(r.get("abnormal_level")));
        out.put("statusFlag", number(r.get("status_flag"), 1));
        out.put("sortNo", number(r.get("sort_no"), 10));
        out.put("createdAt", r.get("created_at") == null ? "" : r.get("created_at").toString());
        return out;
    }
}
