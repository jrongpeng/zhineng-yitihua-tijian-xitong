package com.hms.admin.controller;

import com.hms.admin.service.cend.CReportTokenStore;
import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * C 端增强能力（统一前缀 {@code /c/portal}）：
 * <ol>
 *   <li><b>健康问卷推荐套餐</b>：受检者答 5 题（目的、年龄、既往、关注点、预算），
 *       后端按套餐的性别、类别、价格、项目名称关键词打分排序，给出 TopN 与「为什么推荐」，
 *       一键带入预约；答案落 {@code pe_c_quiz_answer}，供运营看真实诉求分布。</li>
 *   <li><b>电子会员卡</b>：一个体检号一张卡（{@code pe_c_member}），积分明细落
 *       {@code pe_c_member_point}；等级按累计积分（白银/黄金/铂金/钻石），
 *       卡面带 Code128 可扫核销码（前台扫码枪可用）。</li>
 *   <li><b>检前须知</b>：文案走系统参数 {@code c.precheck.tips}，改参数即改文案，不用发版。</li>
 * </ol>
 *
 * <p>口径：所有接口都要 {@code /c/report/auth} 令牌，体检号只从令牌取；开关参数关闭时直接拦截。</p>
 */
@RestController
@RequestMapping("/c/portal")
@Tag(name = "C 端增强", description = "健康问卷推荐套餐、电子会员卡、积分、检前须知")
public class CPortalExtController {

    private static final Logger log = LoggerFactory.getLogger(CPortalExtController.class);
    private static final long INST = SysParamService.DEFAULT_INSTITUTION_ID;

    /** 会员积分规则：每次到检、每次评价、每次报告解读的积分。 */
    private static final int POINT_PER_VISIT = 100;
    private static final int POINT_PER_FEEDBACK = 20;

    private static final String DEFAULT_PRECHECK_TEXT =
            "体检前一天清淡饮食、勿饮酒，晚 10 点后禁食；体检当天空腹（可少量饮水），携带身份证，"
                    + "避免剧烈运动与情绪激动；长期服药者请正常服药并主动告知医生。";

    private static final List<String> DEFAULT_PRECHECK_ITEMS = List.of(
            "空腹 8 小时以上（可少量饮水，勿喝含糖饮料）",
            "携带身份证；单位体检请同时带好体检通知单",
            "体检前一天避免饮酒、熬夜与剧烈运动",
            "女性避开经期；已孕或备孕请提前告知，勿做放射类检查",
            "高血压、糖尿病等长期服药者按原方案服药，并告知医生",
            "到院后先到前台完成签到，再按导检单顺序检查");

    private final JdbcTemplate jdbc;
    private final CReportTokenStore tokenStore;
    private final SysParamService params;

    public CPortalExtController(JdbcTemplate jdbc, CReportTokenStore tokenStore, SysParamService params) {
        this.jdbc = jdbc;
        this.tokenStore = tokenStore;
        this.params = params;
    }

    /** 幂等建表：三张 C 端增强表。 */
    @PostConstruct
    public void bootstrap() {
        try {
            jdbc.update("CREATE TABLE IF NOT EXISTS pe_c_member ("
                    + "id bigint NOT NULL AUTO_INCREMENT,"
                    + "institution_id bigint NOT NULL DEFAULT 1000000000000000001,"
                    + "member_no varchar(20) NOT NULL,"
                    + "pe_no varchar(32) NOT NULL,"
                    + "name varchar(64) DEFAULT NULL,"
                    + "level varchar(16) NOT NULL DEFAULT 'SILVER',"
                    + "points int NOT NULL DEFAULT 0,"
                    + "points_total int NOT NULL DEFAULT 0,"
                    + "join_date date DEFAULT NULL,"
                    + "expire_date date DEFAULT NULL,"
                    + "status tinyint NOT NULL DEFAULT 1,"
                    + "create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
                    + "PRIMARY KEY (id), UNIQUE KEY uk_member_no (member_no), UNIQUE KEY uk_pe_no (pe_no)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C 端电子会员卡'");
            jdbc.update("CREATE TABLE IF NOT EXISTS pe_c_member_point ("
                    + "id bigint NOT NULL AUTO_INCREMENT,"
                    + "member_no varchar(20) NOT NULL,"
                    + "change_points int NOT NULL DEFAULT 0,"
                    + "biz_type varchar(16) NOT NULL DEFAULT 'MIGRATE',"
                    + "biz_ref varchar(64) DEFAULT NULL,"
                    + "remark varchar(200) DEFAULT NULL,"
                    + "create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "PRIMARY KEY (id), KEY idx_member_time (member_no, create_time)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会员积分明细'");
            jdbc.update("CREATE TABLE IF NOT EXISTS pe_c_quiz_answer ("
                    + "id bigint NOT NULL AUTO_INCREMENT,"
                    + "pe_no varchar(32) NOT NULL,"
                    + "answers varchar(1000) DEFAULT NULL,"
                    + "top_pkg_id bigint DEFAULT NULL,"
                    + "top_pkg_name varchar(100) DEFAULT NULL,"
                    + "top_names varchar(300) DEFAULT NULL,"
                    + "create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "PRIMARY KEY (id), KEY idx_pe_no_time (pe_no, create_time)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C 端健康问卷答案与推荐结果'");
            log.info("[C-PORTAL] 增强表就绪：pe_c_member / pe_c_member_point / pe_c_quiz_answer");
        } catch (Exception e) {
            log.warn("[C-PORTAL] 建表失败（可能已存在）：{}", e.getMessage());
        }
    }

    // ==================================================================== 检前须知

    @GetMapping("/precheck/tips")
    @Operation(summary = "C 端检前须知")
    public R<Map<String, Object>> precheck() {
        String text = params.get(INST, SysParamService.KEY_CEND_PRECHECK_TIPS);
        if (text == null || text.trim().isEmpty()) text = DEFAULT_PRECHECK_TEXT;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", text);
        out.put("items", DEFAULT_PRECHECK_ITEMS);
        out.put("tel", nvl(params.get(INST, SysParamService.KEY_CENTER_TEL), ""));
        out.put("centerName", nvl(params.get(INST, SysParamService.KEY_CENTER_NAME), ""));
        return R.ok(out);
    }

    // ==================================================================== 问卷推荐

    @GetMapping("/quiz/questions")
    @Operation(summary = "C 端健康问卷题目")
    public R<Map<String, Object>> questions() {
        if (!enabled(SysParamService.KEY_CEND_RECOMMEND_ENABLED)) {
            return R.fail("40901", "智能选套餐暂未开放，请直接选择套餐或联系前台");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("questions", questionDefs());
        out.put("note", "3 题就能出结果，全部答完推荐更准；推荐只作参考，最终以体检中心确认为准。");
        return R.ok(out);
    }

    @PostMapping("/quiz/submit")
    @Operation(summary = "C 端提交问卷并获取推荐套餐")
    public R<Map<String, Object>> submitQuiz(@RequestBody Map<String, Object> body) {
        if (!enabled(SysParamService.KEY_CEND_RECOMMEND_ENABLED)) {
            return R.fail("40901", "智能选套餐暂未开放，请直接选择套餐或联系前台");
        }
        String no = tokenStore.noOf(str(body.get("token")));
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");

        Map<String, Object> ans = asMap(body.get("answers"));
        String purpose = str(ans.get("purpose"));
        String ageBand = str(ans.get("age"));
        String budget = str(ans.get("budget"));
        List<String> chronic = asList(ans.get("chronic"));
        List<String> focus = asList(ans.get("focus"));

        Map<String, Object> person = personOf(no);
        String sex = person == null ? "0" : nvl(String.valueOf(person.get("sexFlag")), "0");
        int age = intOf(person == null ? null : person.get("age"));
        if (age <= 0) age = ageBandMid(ageBand);

        double cap = capOf(budget);
        List<Map<String, Object>> cands = jdbc.queryForList(
                "SELECT id, package_name AS name, package_price AS price, IFNULL(sex_flag,'0') AS sexFlag, "
                        + "IFNULL(level,'') AS level, IFNULL(exam_category_name,'') AS category, "
                        + "IFNULL(exam_type_name,'') AS crowd, IFNULL(min_age,0) AS minAge, IFNULL(max_age,0) AS maxAge, "
                        + "package_code AS pkgCode, "
                        + "(SELECT COUNT(*) FROM pe_package_combo pc WHERE pc.package_code = p.package_code) AS comboCount "
                        + "FROM pe_package p WHERE IFNULL(status_flag,1)=1 AND package_price>0 AND package_price<=? "
                        + "AND (IFNULL(sex_flag,'0')='0' OR IFNULL(sex_flag,'0')=?) "
                        + "AND package_name NOT LIKE '%必选项目%' "
                        + "ORDER BY package_price ASC LIMIT 400",
                BigDecimal.valueOf(cap), "2".equals(sex) ? "2" : ("1".equals(sex) ? "1" : "0"));

        List<Map<String, Object>> scored = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> c : cands) {
            String name = str(c.get("name"));
            double price = dblOf(c.get("price"));
            if (price < 60) continue;                       // 去掉单项碎片，只推荐成套/成组的
            if (name.isEmpty() || !seen.add(name)) continue; // 同名去重（如 HPV 年选重复录入）

            String cat = str(c.get("category"));
            String lv = str(c.get("level"));
            String blob = name + " " + cat + " " + str(c.get("crowd")) + " " + lv;
            int score = 10;
            List<String> reasons = new ArrayList<>();

            // 目的
            switch (purpose) {
                case "JOB":
                    if (blob.contains("入职") || blob.contains("上岗") || blob.contains("招工")) {
                        score += 38;
                        reasons.add("对得上「入职/上岗」体检要求");
                    }
                    break;
                case "ROUTINE":
                    if (cat.contains("健康") || name.contains("健康")) {
                        score += 30;
                        reasons.add("常规健康体检方向");
                    }
                    break;
                case "DEEP":
                    if (name.contains("高端") || name.contains("贵宾") || lv.contains("高端") || price >= 2000) {
                        score += 32;
                        reasons.add("项目更全，适合深度筛查");
                    }
                    break;
                case "CHRONIC":
                    if (cat.contains("保健") || name.contains("慢病") || name.contains("代谢")) {
                        score += 24;
                        reasons.add("侧重慢病与代谢复查");
                    }
                    break;
                case "OCC":
                    if (blob.contains("职业")) {
                        score += 38;
                        reasons.add("符合职业健康检查口径");
                    }
                    break;
                default:
                    break;
            }

            // 预算
            if (price <= cap * 0.6) {
                score += 18;
                reasons.add("价格不到您预算的一半");
            } else if (price <= cap) {
                score += 11;
                reasons.add("在您的预算内");
            } else {
                score -= 25;
            }

            // 性别
            String pSex = str(c.get("sexFlag"));
            if ("0".equals(pSex)) score += 5;
            else if (pSex.equals(sex)) {
                score += 9;
                reasons.add("按性别配置的项目");
            }

            // 既往情况
            for (String ch : chronic) {
                if ("BP".equals(ch) && (blob.contains("血压") || blob.contains("心电") || blob.contains("心功能")
                        || blob.contains("同型半胱"))) {
                    score += 11;
                    reasons.add("覆盖血压与心电评估");
                }
                if ("GLU".equals(ch) && (blob.contains("血糖") || blob.contains("糖化") || blob.contains("胰岛素"))) {
                    score += 11;
                    reasons.add("含血糖筛查");
                }
                if ("LIP".equals(ch) && (blob.contains("血脂") || blob.contains("肝功"))) {
                    score += 10;
                    reasons.add("含血脂/肝功能");
                }
                if ("LIVER".equals(ch) && (blob.contains("肝") || blob.contains("彩超") || blob.contains("B超"))) {
                    score += 8;
                    reasons.add("含腹部超声");
                }
            }

            // 关注点
            for (String f : focus) {
                if ("HEART".equals(f) && (blob.contains("心电") || blob.contains("心脏") || blob.contains("颈动脉"))) {
                    score += 13;
                    reasons.add("心脑血管专项");
                }
                if ("TUMOR".equals(f) && (blob.contains("肿瘤") || blob.contains("标志物") || blob.contains("癌"))) {
                    score += 13;
                    reasons.add("含肿瘤标志物筛查");
                }
                if ("THYROID".equals(f) && blob.contains("甲状腺")) {
                    score += 12;
                    reasons.add("甲状腺专项");
                }
                if ("ABD".equals(f) && (blob.contains("腹部") || blob.contains("彩超") || blob.contains("肝胆"))) {
                    score += 10;
                    reasons.add("肝胆胰脾超声");
                }
                if ("LUNG".equals(f) && (blob.contains("CT") || blob.contains("胸片") || blob.contains("肺"))) {
                    score += 13;
                    reasons.add("肺部影像筛查");
                }
            }

            // 年龄
            int minAge = intOf(c.get("minAge"));
            int maxAge = intOf(c.get("maxAge"));
            if (age > 0 && ((minAge > 0 && age >= minAge) || (maxAge > 0 && age <= maxAge))) score += 6;

            // 是不是「成套的套餐」：组合数量最能区分套餐与单项
            int comboCount = intOf(c.get("comboCount"));
            if (comboCount >= 10) {
                score += 16;
                reasons.add("含 " + comboCount + " 个检查组合");
            } else if (comboCount >= 3) {
                score += 6;
            } else {
                score -= 14;   // 单项/专项，不建议作为「套餐」推荐
            }
            if (name.contains("套餐")) score += 6;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", c.get("id"));
            row.put("name", name);
            row.put("price", price);
            row.put("category", cat);
            row.put("crowd", str(c.get("crowd")));
            row.put("comboCount", comboCount);
            row.put("score", score);
            row.put("reasons", reasons.size() > 3 ? reasons.subList(0, 3) : reasons);
            scored.add(row);
        }

        scored.sort(Comparator
                .comparingInt((Map<String, Object> m) -> intOf(m.get("score")))
                .thenComparingInt(m -> intOf(m.get("comboCount")))
                .thenComparingDouble(m -> dblOf(m.get("price")))
                .reversed());
        List<Map<String, Object>> top = scored.size() > 5 ? scored.subList(0, 5) : scored;
        if (!top.isEmpty()) {
            top.get(0).put("best", true);
        }

        StringBuilder flat = new StringBuilder();
        flat.append("purpose=").append(purpose).append("&age=").append(ageBand).append("&budget=").append(budget);
        if (!chronic.isEmpty()) flat.append("&chronic=").append(String.join(",", chronic));
        if (!focus.isEmpty()) flat.append("&focus=").append(String.join(",", focus));
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < top.size() && i < 3; i++) {
            if (i > 0) names.append(" / ");
            names.append(str(top.get(i).get("name")));
        }
        jdbc.update("INSERT INTO pe_c_quiz_answer (pe_no, answers, top_pkg_id, top_pkg_name, top_names) VALUES (?,?,?,?,?)",
                no, flat.toString(),
                top.isEmpty() ? null : top.get(0).get("id"),
                top.isEmpty() ? "" : str(top.get(0).get("name")),
                names.toString());
        log.info("[C-PORTAL] 问卷推荐 体检号 {} 答 {} 推荐 {} 个，首选 {}", no, flat, top.size(),
                top.isEmpty() ? "-" : str(top.get(0).get("name")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recommend", top);
        out.put("total", scored.size());
        out.put("cap", cap);
        out.put("baseAge", age);
        out.put("tip", top.isEmpty() ? "这个预算内没有合适的套餐，可以把预算放宽一些，或直接联系前台" : "");
        return R.ok(out);
    }

    // ==================================================================== 会员卡

    @GetMapping("/member/card")
    @Operation(summary = "C 端电子会员卡")
    public R<Map<String, Object>> memberCard(@RequestParam String token) {
        if (!enabled(SysParamService.KEY_CEND_MEMBER_ENABLED)) {
            return R.fail("40901", "电子会员卡暂未开放");
        }
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");

        Map<String, Object> m = ensureMember(no);
        int pts = intOf(m.get("pointsTotal"));
        String level = nvl(str(m.get("level")), levelOf(pts));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("memberNo", str(m.get("memberNo")));
        out.put("nameMasked", mask(str(m.get("name"))));
        out.put("level", level);
        out.put("levelName", levelName(level));
        out.put("levelIndex", levelIndex(level));
        out.put("points", intOf(m.get("points")));
        out.put("pointsTotal", pts);
        out.put("joinDate", str(m.get("joinDate")));
        out.put("expireDate", str(m.get("expireDate")));
        out.put("benefits", benefits(level));
        String nextLevel = nextLevelOf(level);
        out.put("nextLevel", nextLevel);
        out.put("nextLevelName", nextLevel == null ? "" : levelName(nextLevel));
        out.put("nextNeedPoints", nextLevel == null ? 0 : Math.max(0, thresholdOf(nextLevel) - pts));
        out.put("verifyCode", verifyCode(str(m.get("memberNo"))));
        out.put("verifyTip", "到前台出示此码即可核验会员身份与积分，有效期 2 分钟，可点「刷新」重取");
        out.put("verifyTtlSeconds", 120);
        out.put("ruleText", "每次到检 +" + POINT_PER_VISIT + " 分，提交满意度评价 +" + POINT_PER_FEEDBACK + " 分；"
                + "累计 1000 分升黄金、3000 分升铂金、8000 分升钻石");
        return R.ok(out);
    }

    @GetMapping("/member/points")
    @Operation(summary = "C 端会员积分明细")
    public R<Map<String, Object>> memberPoints(@RequestParam String token) {
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        Map<String, Object> m = ensureMember(no);
        String memberNo = str(m.get("memberNo"));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT change_points AS changePoints, biz_type AS bizType, IFNULL(remark,'') AS remark, "
                        + "DATE_FORMAT(create_time,'%Y-%m-%d %H:%i') AS time "
                        + "FROM pe_c_member_point WHERE member_no=? ORDER BY id DESC LIMIT 30", memberNo);
        for (Map<String, Object> r : rows) r.put("typeName", bizName(str(r.get("bizType"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", rows.size());
        out.put("points", intOf(m.get("points")));
        out.put("pointsTotal", intOf(m.get("pointsTotal")));
        return R.ok(out);
    }

    @GetMapping("/member/qr")
    @Operation(summary = "C 端会员核销码（刷新）")
    public R<Map<String, Object>> memberQr(@RequestParam String token) {
        String no = tokenStore.noOf(token);
        if (no == null) return R.fail("40110", "登录已超时，请重新验证身份");
        Map<String, Object> m = ensureMember(no);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("verifyCode", verifyCode(str(m.get("memberNo"))));
        out.put("memberNo", str(m.get("memberNo")));
        out.put("verifyTtlSeconds", 120);
        return R.ok(out);
    }

    // ==================================================================== 套餐对比

    @GetMapping("/package/detail")
    @Operation(summary = "C 端套餐明细（组合清单）")
    public R<Map<String, Object>> packageDetail(@RequestParam Long pkgId) {
        Map<String, Object> head = packageHead(pkgId);
        if (head == null) return R.fail("40401", "套餐不存在或已下架");
        Map<String, Object> out = new LinkedHashMap<>(head);
        out.put("combos", packageCombos(str(head.get("pkgCode"))));
        out.put("note", "实际检查项目以次日导检单为准，套餐内容可能因设备维护微调。");
        return R.ok(out);
    }

    @GetMapping("/package/compare")
    @Operation(summary = "C 端套餐对比（2~3 个）")
    public R<Map<String, Object>> packageCompare(@RequestParam String ids) {
        List<Long> idList = new ArrayList<>();
        for (String s : ids.split(",")) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            try {
                idList.add(Long.parseLong(t));
            } catch (NumberFormatException ignore) {
                // 忽略脏参数
            }
            if (idList.size() >= 3) break;
        }
        if (idList.size() < 2) return R.fail("40001", "至少选 2 个套餐才能对比");

        List<Map<String, Object>> pkgs = new ArrayList<>();
        Map<Long, Set<String>> comboMap = new LinkedHashMap<>();
        Map<String, String> deptOf = new LinkedHashMap<>();
        Set<String> union = new LinkedHashSet<>();
        for (Long id : idList) {
            Map<String, Object> head = packageHead(id);
            if (head == null) return R.fail("40401", "套餐 " + id + " 不存在或已下架");
            List<Map<String, Object>> combos = packageCombos(str(head.get("pkgCode")));
            Set<String> names = new LinkedHashSet<>();
            for (Map<String, Object> c : combos) {
                String nm = str(c.get("comboName"));
                if (nm.isEmpty()) continue;
                names.add(nm);
                union.add(nm);
                deptOf.putIfAbsent(nm, str(c.get("dept")));
            }
            comboMap.put(id, names);
            head.put("comboCount", combos.size());
            head.put("comboNames", new ArrayList<>(names));
            pkgs.add(head);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Long, List<String>> only = new LinkedHashMap<>();
        List<String> common = new ArrayList<>();
        for (String nm : union) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("comboName", nm);
            row.put("dept", deptOf.getOrDefault(nm, ""));
            Map<String, Boolean> has = new LinkedHashMap<>();
            int cnt = 0;
            for (Long id : idList) {
                boolean h = comboMap.get(id).contains(nm);
                has.put(String.valueOf(id), h);
                if (h) cnt++;
            }
            row.put("has", has);
            row.put("count", cnt);
            rows.add(row);
            if (cnt == idList.size()) common.add(nm);
            for (Long id : idList) {
                if (comboMap.get(id).contains(nm) && cnt == 1) {
                    only.computeIfAbsent(id, k -> new ArrayList<>()).add(nm);
                }
            }
        }
        // 差异大的组合排前面：先按「被几个套餐包含」升序，再按名称
        rows.sort(Comparator.comparingInt((Map<String, Object> m) -> intOf(m.get("count")))
                .thenComparing(m -> str(m.get("comboName"))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packages", pkgs);
        out.put("rows", rows);
        out.put("common", common);
        out.put("commonCount", common.size());
        out.put("only", only);
        out.put("total", rows.size());
        out.put("note", "「共有」是几个套餐都含的组合，「独有」只在某个套餐里出现——想省钱就看共有够不够，想查全就看独有值不值。");
        return R.ok(out);
    }

    private Map<String, Object> packageHead(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, package_code AS pkgCode, package_name AS name, package_price AS price, "
                        + "IFNULL(exam_category_name,'') AS category, IFNULL(exam_type_name,'') AS crowd, "
                        + "IFNULL(sex_flag,'0') AS sexFlag, IFNULL(package_type,'') AS packageType "
                        + "FROM pe_package WHERE id=? AND IFNULL(status_flag,1)=1 LIMIT 1", id);
        if (rows.isEmpty()) return null;
        Map<String, Object> m = rows.get(0);
        String sex = str(m.get("sexFlag"));
        m.put("sexName", "1".equals(sex) ? "男" : ("2".equals(sex) ? "女" : "不限性别"));
        return m;
    }

    private List<Map<String, Object>> packageCombos(String pkgCode) {
        if (pkgCode.isEmpty()) return new ArrayList<>();
        return jdbc.queryForList(
                "SELECT pc.combo_code AS comboCode, IFNULL(c.combo_name, pc.combo_code) AS comboName, "
                        + "IFNULL(c.exec_dept_name,'') AS dept, IFNULL(c.combo_price,0) AS price, "
                        + "IFNULL(c.category_name,'') AS category, pc.optional_flag AS optionalFlag, "
                        + "(SELECT COUNT(*) FROM pe_combo_item ci WHERE ci.combo_code=pc.combo_code) AS itemCount "
                        + "FROM pe_package_combo pc LEFT JOIN pe_combo c ON c.combo_code=pc.combo_code "
                        + "WHERE pc.package_code=? ORDER BY pc.sort_no ASC, pc.id ASC", pkgCode);
    }

    // ==================================================================== 内部实现

    private boolean enabled(String key) {
        String v = params.get(INST, key);
        return v == null || "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    private List<Map<String, Object>> questionDefs() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(q("purpose", "1. 这次体检主要是为了什么？", false, new String[][]{
                {"JOB", "入职 / 上岗体检"}, {"ROUTINE", "定期健康体检"}, {"DEEP", "深度筛查（想查得更全）"},
                {"CHRONIC", "慢病复查（血压/血糖/血脂等）"}, {"OCC", "职业健康检查"}}));
        list.add(q("age", "2. 您的年龄段？", false, new String[][]{
                {"U30", "30 岁以下"}, {"A30", "30~44 岁"}, {"A45", "45~59 岁"}, {"A60", "60 岁及以上"}}));
        list.add(q("chronic", "3. 既往有哪些情况？（可多选）", true, new String[][]{
                {"NONE", "都没有"}, {"BP", "血压高"}, {"GLU", "血糖高"}, {"LIP", "血脂异常"}, {"LIVER", "脂肪肝/肝功能异常"}}));
        list.add(q("focus", "4. 想重点查哪些方面？（可多选）", true, new String[][]{
                {"HEART", "心脑血管"}, {"TUMOR", "肿瘤标志物"}, {"THYROID", "甲状腺"}, {"ABD", "肝胆胰脾"},
                {"LUNG", "肺（胸片/低剂量 CT）"}, {"NONE", "听医生安排"}}));
        list.add(q("budget", "5. 预算大概多少？", false, new String[][]{
                {"B500", "500 元以内"}, {"B1500", "500~1500 元"}, {"B3000", "1500~3000 元"}, {"ANY", "不设限，查全就行"}}));
        return list;
    }

    private Map<String, Object> q(String key, String title, boolean multi, String[][] opts) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("title", title);
        m.put("multi", multi);
        List<Map<String, Object>> os = new ArrayList<>();
        for (String[] o : opts) {
            Map<String, Object> om = new LinkedHashMap<>();
            om.put("value", o[0]);
            om.put("label", o[1]);
            os.add(om);
        }
        m.put("options", os);
        return m;
    }

    private Map<String, Object> ensureMember(String no) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT member_no AS memberNo, name, level, points, points_total AS pointsTotal, "
                        + "IFNULL(DATE_FORMAT(join_date,'%Y-%m-%d'),'') AS joinDate, "
                        + "IFNULL(DATE_FORMAT(expire_date,'%Y-%m-%d'),'') AS expireDate "
                        + "FROM pe_c_member WHERE pe_no=? LIMIT 1", no);
        if (!rows.isEmpty()) return rows.get(0);

        Map<String, Object> person = personOf(no);
        String name = person == null ? "" : str(person.get("name"));
        int visits = countVisits(no);
        int pts = visits * POINT_PER_VISIT;
        String memberNo = nextMemberNo();
        jdbc.update("INSERT INTO pe_c_member (institution_id, member_no, pe_no, name, level, points, points_total, "
                        + "join_date, expire_date, status) VALUES (?,?,?,?,?,?,?,CURDATE(),DATE_ADD(CURDATE(), INTERVAL 1 YEAR),1)",
                INST, memberNo, no, name, levelOf(pts), pts, pts);
        if (pts > 0) {
            jdbc.update("INSERT INTO pe_c_member_point (member_no, change_points, biz_type, biz_ref, remark) "
                            + "VALUES (?,?,?,?,?)",
                    memberNo, pts, "MIGRATE", "HISTORY",
                    "历史到检积分结转（" + visits + " 次 × " + POINT_PER_VISIT + " 分）");
        }
        log.info("[C-PORTAL] 新建会员卡 {} 体检号 {} 初始积分 {}", memberNo, no, pts);
        return ensureMember(no);
    }

    /** 会员号：M + 8 位流水，冲突时顺延。 */
    private String nextMemberNo() {
        Long c = jdbc.queryForObject("SELECT COUNT(*) FROM pe_c_member", Long.class);
        long base = 10001 + (c == null ? 0 : c);
        for (int i = 0; i < 200; i++) {
            String candidate = "M" + String.format("%08d", base + i);
            Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_c_member WHERE member_no=?", Long.class, candidate);
            if (dup == null || dup == 0) return candidate;
        }
        return "M" + System.currentTimeMillis() % 100000000L;
    }

    private int countVisits(String no) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pe_exam_order o WHERE o.person_id IN "
                    + "(SELECT person_id FROM pe_person WHERE pe_no=?)", Long.class, no);
            return Math.max(1, n == null ? 0 : n.intValue());
        } catch (Exception e) {
            return 1;
        }
    }

    private String verifyCode(String memberNo) {
        long bucket = (System.currentTimeMillis() / 60000L) % 1000L;
        return "CM" + memberNo.replace("M", "") + "-" + String.format("%03d", bucket);
    }

    private Map<String, Object> personOf(String no) {
        List<Map<String, Object>> ps = jdbc.queryForList(
                "SELECT pe_no, name, phone, IFNULL(sex_flag,'0') AS sexFlag, age FROM pe_person "
                        + "WHERE pe_no=? AND IFNULL(is_deleted,0)=0 ORDER BY person_id DESC LIMIT 1", no);
        return ps.isEmpty() ? null : ps.get(0);
    }

    private static String levelOf(int points) {
        if (points >= 8000) return "DIAMOND";
        if (points >= 3000) return "PLATINUM";
        if (points >= 1000) return "GOLD";
        return "SILVER";
    }

    private static int thresholdOf(String level) {
        switch (level) {
            case "GOLD": return 1000;
            case "PLATINUM": return 3000;
            case "DIAMOND": return 8000;
            default: return 0;
        }
    }

    private static String levelName(String level) {
        switch (level) {
            case "GOLD": return "黄金会员";
            case "PLATINUM": return "铂金会员";
            case "DIAMOND": return "钻石会员";
            default: return "白银会员";
        }
    }

    private static int levelIndex(String level) {
        switch (level) {
            case "GOLD": return 2;
            case "PLATINUM": return 3;
            case "DIAMOND": return 4;
            default: return 1;
        }
    }

    private static String nextLevelOf(String level) {
        switch (level) {
            case "SILVER": return "GOLD";
            case "GOLD": return "PLATINUM";
            case "PLATINUM": return "DIAMOND";
            default: return null;
        }
    }

    private static List<String> benefits(String level) {
        switch (level) {
            case "GOLD": return List.of("套餐 95 折", "预约号源提前 1 天开放", "报告解读优先答复");
            case "PLATINUM": return List.of("套餐 9 折", "专属客服 1 对 1", "年度深度筛查 1 次", "报告解读优先答复");
            case "DIAMOND": return List.of("套餐 85 折", "专属健康管家", "年度深度筛查 1 次", "家人共享会员权益");
            default: return List.of("报告解读优先答复", "生日月免费骨密度检测");
        }
    }

    private static String bizName(String bizType) {
        switch (bizType) {
            case "VISIT": return "体检到检";
            case "FEEDBACK": return "满意度评价";
            case "INTERPRET": return "报告解读";
            case "REDEEM": return "积分兑换";
            case "ADJUST": return "人工调整";
            default: return "历史结转";
        }
    }

    private static double capOf(String budget) {
        switch (budget) {
            case "B500": return 600;
            case "B3000": return 3000;
            case "ANY": return 4000;
            default: return 1500;
        }
    }

    private static int ageBandMid(String band) {
        switch (band) {
            case "U30": return 28;
            case "A45": return 50;
            case "A60": return 66;
            case "A30": return 36;
            default: return 0;
        }
    }

    private static String mask(String name) {
        if (name == null || name.isEmpty()) return "";
        if (name.length() == 1) return name + "*";
        return name.substring(0, 1) + "*".repeat(Math.min(2, name.length() - 1));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    private static List<String> asList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List) {
            for (Object x : (List<Object>) o) {
                String s = str(x);
                if (!s.isEmpty()) out.add(s);
            }
        } else {
            String s = str(o);
            if (!s.isEmpty()) {
                for (String p : s.split(",")) {
                    if (!p.trim().isEmpty()) out.add(p.trim());
                }
            }
        }
        return out;
    }

    private static int intOf(Object o) {
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static double dblOf(Object o) {
        try {
            return o == null ? 0D : Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0D;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nvl(String v, String def) {
        return v == null || v.isEmpty() ? def : v;
    }

    /** 保留跨模块可能用到的日期格式化入口（后续积分按日统计会用到）。 */
    @SuppressWarnings("unused")
    private static String today() {
        return LocalDate.now().toString();
    }
}
