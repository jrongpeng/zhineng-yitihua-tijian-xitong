package com.hms.admin.v2;

import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * V2.0 新增接口的演示数据仓储（内存态）。
 *
 * <p>批次一、二的正式表结构见 sql/v2-upgrade.sql；此处以内存态提供可联调的
 * 读写语义（含初始数据），前端可直接验证九项优化的交互闭环。生产接入时把
 * 各方法替换为对应 Mapper 即可，接口契约不变。</p>
 *
 * @author hms
 */
@Component
public class V2DataStore {

    private final AtomicLong seq = new AtomicLong(20000);

    /** 体检类型字典（4 类 + 扩展项）。 */
    public final List<Map<String, Object>> examTypes = new CopyOnWriteArrayList<>();
    /** 报告模板：examType -&gt; 模板列表。 */
    public final Map<String, List<Map<String, Object>>> reportTemplates = new ConcurrentHashMap<>();
    /** 知识库维护三页数据。 */
    public final List<Map<String, Object>> kbExamItems = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> kbComboItems = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> kbPackages = new CopyOnWriteArrayList<>();
    /** 团体合同 / 合同套餐 / 名单。 */
    public final List<Map<String, Object>> contracts = new CopyOnWriteArrayList<>();
    public final Map<String, List<Map<String, Object>>> contractPackages = new ConcurrentHashMap<>();
    public final Map<String, List<Map<String, Object>>> rosters = new ConcurrentHashMap<>();
    /** 结算单与折扣审批单。 */
    public final List<Map<String, Object>> settlements = new CopyOnWriteArrayList<>();
    public final List<Map<String, Object>> discountApplies = new CopyOnWriteArrayList<>();
    /** 登记后追加项目：visitNo -&gt; 明细。 */
    public final Map<String, List<Map<String, Object>>> addItems = new ConcurrentHashMap<>();
    /** 菜单点击次数：userId:menuCode -&gt; count（持久化语义，清缓存不丢）。 */
    public final Map<String, Integer> menuClicks = new ConcurrentHashMap<>();
    /** 菜单名称缓存：menuCode -&gt; menuName。 */
    public final Map<String, String> menuNames = new ConcurrentHashMap<>();
    /** 用户自定义常用功能排序：userId -&gt; 排序列表。 */
    public final Map<String, List<Map<String, Object>>> menuSorts = new ConcurrentHashMap<>();
    /** 菜单折叠状态：userId -&gt; collapsed。 */
    public final Map<String, Boolean> menuCollapse = new ConcurrentHashMap<>();
    /** 自定义图标：menuCode -&gt; {iconType, iconPath}。 */
    public final Map<String, Map<String, Object>> customIcons = new ConcurrentHashMap<>();
    /** 列筛选条件记忆：userId:pageCode -&gt; conditions。 */
    public final Map<String, Map<String, Object>> filterMemory = new ConcurrentHashMap<>();
    /** 列筛选禁用配置：pageCode -&gt; 禁用列集合（* 为全局）。 */
    public final Map<String, Set<String>> filterDisabled = new ConcurrentHashMap<>();
    /** 全量操作日志。 */
    public final List<Map<String, Object>> operLogs = new CopyOnWriteArrayList<>();
    /** 现场登记记录（visit_register 表未就绪时的内存兜底，保证演示闭环）。 */
    public final List<Map<String, Object>> registers = new CopyOnWriteArrayList<>();
    /** V3：导检单/条码单模板：templateType -> 模板（DB 未就绪时的内存兜底）。 */
    public final Map<String, Map<String, Object>> slipTemplates = new ConcurrentHashMap<>();
    /** V3：体检科室（图一「编辑科室」字段），DB 未就绪时的内存兜底。 */
    public final List<Map<String, Object>> examDepartments = new CopyOnWriteArrayList<>();
    /** V3：科室结果录入：visitNo -> 结果明细。 */
    public final Map<String, List<Map<String, Object>>> deptResults = new ConcurrentHashMap<>();

    // ==================== V5：两层关系 + 三处双表格 ====================
    /** V5：组合项目 -> 体检项目子项（comboCode -> 子项行，含 sortNo）。 */
    public final Map<String, List<Map<String, Object>>> comboChildren = new ConcurrentHashMap<>();
    /** V5：套餐 -> 组合项目绑定（packageCode -> 组合项目行，含 sortNo）。 */
    public final Map<String, List<Map<String, Object>>> packageCombos = new ConcurrentHashMap<>();
    /** V5：订单 -> 组合项目（visitNo -> 已选行，含 source 来源标记、sortNo）。 */
    public final Map<String, List<Map<String, Object>>> visitCombos = new ConcurrentHashMap<>();

    public V2DataStore() {
        initExamTypes();
        initKb();
        initContracts();
        initFilterConfig();
        initSlipTemplates();
        initExamDepartments();
        initV5Relations();
    }

    /** V5：从知识库已有 children 编码串初始化两层关系，保证演示闭环与旧数据一致。 */
    private void initV5Relations() {
        for (Map<String, Object> combo : kbComboItems) {
            String code = str(combo.get("id"), "");
            String children = str(combo.get("children"), "");
            List<Map<String, Object>> rows = new CopyOnWriteArrayList<>();
            int sort = 1;
            for (String itemCode : children.split(",")) {
                if (itemCode.isBlank() || "-".equals(itemCode)) continue;
                Map<String, Object> item = kbExamItems.stream()
                        .filter(x -> itemCode.equals(str(x.get("id"), ""))).findFirst().orElse(null);
                if (item == null) continue;
                Map<String, Object> r = new LinkedHashMap<>(item);
                r.put("sortNo", sort++);
                rows.add(r);
            }
            comboChildren.put(code, rows);
        }
        for (Map<String, Object> pkg : kbPackages) {
            String code = str(pkg.get("id"), "");
            String children = str(pkg.get("children"), "");
            List<Map<String, Object>> rows = new CopyOnWriteArrayList<>();
            int sort = 1;
            for (String comboCode : children.split(",")) {
                if (comboCode.isBlank() || "-".equals(comboCode)) continue;
                Map<String, Object> combo = kbComboItems.stream()
                        .filter(x -> comboCode.equals(str(x.get("id"), ""))).findFirst().orElse(null);
                if (combo == null) continue;
                Map<String, Object> r = new LinkedHashMap<>(combo);
                r.put("sortNo", sort++);
                rows.add(r);
            }
            packageCombos.put(code, rows);
        }
    }

    private static String str(Object o, String d) {
        return o == null ? d : String.valueOf(o);
    }

    public long nextId() {
        return seq.incrementAndGet();
    }

    private void initExamTypes() {
        examTypes.add(dictItem("HEALTH", "健康体检", "1", 1, null));
        examTypes.add(dictItem("OCCUP", "职业病体检", "2", 2,
                Map.of("hazardFactors", List.of("粉尘", "噪声", "化学毒物", "放射线"), "certificateMark", false)));
        examTypes.add(dictItem("CERT", "健康证体检", "3", 3,
                Map.of("hazardFactors", List.of(), "certificateMark", true, "validMonths", 12)));
        examTypes.add(dictItem("STUDENT", "学生体检", "4", 4, null));
        reportTemplates.put("HEALTH", List.of(tpl("TPL-HEALTH", "通用健康体检报告", "v1.0")));
        reportTemplates.put("OCCUP", List.of(tpl("TPL-OCCUP", "职业健康检查报告", "v1.0"), tpl("TPL-OCCUP-2", "职业病诊断报告", "v1.1")));
        reportTemplates.put("CERT", List.of(tpl("TPL-CERT", "健康证报告", "v1.0")));
        reportTemplates.put("STUDENT", List.of(tpl("TPL-STUDENT", "学生健康体检报告", "v1.0")));
    }

    private Map<String, Object> dictItem(String code, String name, String value, int sort, Map<String, Object> ext) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("itemCode", code);
        m.put("itemName", name);
        m.put("itemValue", value);
        m.put("sortNo", sort);
        m.put("extJson", ext);
        return m;
    }

    private Map<String, Object> tpl(String id, String name, String version) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateId", id);
        m.put("templateName", name);
        m.put("templateVersion", version);
        return m;
    }

    private void initKb() {
        kbExamItems.add(withDept(kbRow("ITEM-001", "血常规", "HEALTH", 25.00, 2, "总院"), "检验科", 1, 1));
        kbExamItems.add(withDept(kbRow("ITEM-002", "肝功能五项", "HEALTH", 60.00, 2, "总院"), "检验科", 2, 2));
        kbExamItems.add(withDept(kbRow("ITEM-003", "胸部DR", "OCCUP", 90.00, 1, "东院"), "影像科", 3, 3));
        kbExamItems.add(withDept(kbRow("ITEM-004", "纯音测听", "OCCUP", 45.00, 1, "东院"), "耳鼻喉科", 4, 4));
        kbExamItems.add(withDept(kbRow("ITEM-005", "内科查体", "CERT", 20.00, 2, "总院"), "内科", 5, 5));
        kbExamItems.add(withDept(kbRow("ITEM-006", "视力检查", "STUDENT", 10.00, 2, "总院"), "眼科", 6, 6));
        String[][] combos = {
                {"COMBO-001", "基础检验组合", "ITEM-001,ITEM-002", "HEALTH", "2", "总院", "检验科", "1", "1"},
                {"COMBO-002", "职业危害筛查组合", "ITEM-003,ITEM-004", "OCCUP", "1", "东院", "影像科", "2", "2"},
                {"COMBO-003", "学生基础组合", "ITEM-001,ITEM-006", "STUDENT", "2", "总院", "检验科", "3", "3"}
        };
        for (String[] p : combos) {
            kbComboItems.add(withDept(kbRow(p[0], p[1], p[3], 0.00, Integer.parseInt(p[4]), p[5], p[2]),
                    p[6], Integer.parseInt(p[7]), Integer.parseInt(p[8])));
        }
        for (String c : List.of("PKG-001|入职体检套餐|HEALTH|COMBO-001|2|总院|280.00",
                "PKG-002|职业健康检查套餐|OCCUP|COMBO-002|1|东院|460.00",
                "PKG-003|健康证办理套餐|CERT|-|2|总院|120.00",
                "PKG-004|学生体检套餐|STUDENT|COMBO-003|2|总院|150.00")) {
            String[] p = c.split("\\|");
            kbPackages.add(kbRow(p[0], p[1], p[2], Double.parseDouble(p[6]), Integer.parseInt(p[4]), p[5], p[3]));
        }
    }

    private Map<String, Object> kbRow(String code, String name, String examType, double price, int scope, String campus) {
        return kbRow(code, name, examType, price, scope, campus, "");
    }

    private Map<String, Object> kbRow(String code, String name, String examType, double price,
                                      int scope, String campus, String children) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", code);
        m.put("code", code);
        m.put("name", name);
        m.put("examType", examType);
        m.put("price", price);
        m.put("shareScope", scope);
        m.put("shareScopeName", scope == 1 ? "分院独享" : "全院共享");
        m.put("campusName", campus);
        m.put("children", children);
        m.put("deptName", "");
        m.put("guideSortNo", 0);
        m.put("reportSortNo", 0);
        m.put("status", 1);
        return m;
    }

    /** V3：为知识库行补科室名称与导检单 / 报告单双排序。 */
    private Map<String, Object> withDept(Map<String, Object> row, String dept, int guideSort, int reportSort) {
        row.put("deptName", dept);
        row.put("guideSortNo", guideSort);
        row.put("reportSortNo", reportSort);
        return row;
    }

    /** V3：导检单 / 条码单模板默认占位；字段布局由前端 designer 保存后覆盖。 */
    private void initSlipTemplates() {
        Map<String, Object> guide = new LinkedHashMap<>();
        guide.put("templateType", "GUIDE");
        guide.put("templateName", "标准导检单");
        guide.put("pageWidth", 210);
        guide.put("pageHeight", 297);
        guide.put("pageOrientation", "portrait");
        guide.put("title", "体检导检单");
        guide.put("fontSize", 13);
        guide.put("fieldsJson", "[]");
        guide.put("barcodeStyle", "CODE128");
        guide.put("barcodeHeight", 40);
        guide.put("barcodeShowText", 1);
        slipTemplates.put("GUIDE", guide);

        Map<String, Object> barcode = new LinkedHashMap<>(guide);
        barcode.put("templateType", "BARCODE");
        barcode.put("templateName", "标准条码单");
        barcode.put("pageWidth", 80);
        barcode.put("pageHeight", 50);
        barcode.put("pageOrientation", "landscape");
        barcode.put("title", "体检条码单");
        barcode.put("fontSize", 12);
        barcode.put("barcodeHeight", 36);
        slipTemplates.put("BARCODE", barcode);
    }

    /** V3：体检科室（图一「编辑科室」字段：含三项病史与全科体检标记）。 */
    private void initExamDepartments() {
        examDepartments.add(examDept("ED-001", "一般检查", 1, "身高体重血压等基础检查", "否", "无", "无", "无"));
        examDepartments.add(examDept("ED-002", "内科", 2, "内科常规查体", "否", "有", "有", "有"));
        examDepartments.add(examDept("ED-003", "外科", 3, "外科常规查体", "否", "有", "无", "有"));
        examDepartments.add(examDept("ED-004", "检验科", 4, "采血与生化检验", "是", "无", "无", "无"));
        examDepartments.add(examDept("ED-005", "影像科", 5, "DR / CT / 超声", "是", "无", "无", "无"));
    }

    private Map<String, Object> examDept(String id, String name, int sortNo, String remark,
                                         String generalFlag, String disease, String family, String surgery) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("deptCode", String.format("KS%06d", 900000 + sortNo));  // 演示数据编码，避开自动生成序列
        m.put("deptName", name);
        m.put("sortNo", sortNo);
        m.put("remark", remark);
        m.put("generalFlag", generalFlag);
        m.put("diseaseHistory", disease);
        m.put("familyHistory", family);
        m.put("surgeryHistory", surgery);
        m.put("status", 1);
        return m;
    }

    private void initContracts() {
        contracts.add(contract(9301L, "HT-2026-001", "2026年度员工健康体检合同",
                1000000000000000101L, "星辰科技有限公司", "2026-01-01", "2026-12-31", 1, "HEALTH"));
        contracts.add(contract(9302L, "HT-2026-002", "2026年度职业健康检查合同",
                1000000000000000101L, "星辰科技有限公司", "2026-03-01", "2026-09-30", 1, "OCCUP"));
        contracts.add(contract(9303L, "HT-2025-018", "2025年度学生体检合同",
                1000000000000000102L, "明德教育集团", "2025-09-01", "2025-12-31", 3, "STUDENT"));

        contractPackages.put("9301", new CopyOnWriteArrayList<>(List.of(
                pkg(9401L, "入职体检套餐", "HEALTH", 280.00, 2),
                pkg(9402L, "健康证办理套餐", "CERT", 120.00, 2))));
        contractPackages.put("9302", new CopyOnWriteArrayList<>(List.of(
                pkg(9403L, "职业健康检查套餐", "OCCUP", 460.00, 1))));
        contractPackages.put("9303", new CopyOnWriteArrayList<>(List.of(
                pkg(9404L, "学生体检套餐", "STUDENT", 150.00, 2))));

        rosters.put("9301", new CopyOnWriteArrayList<>(List.of(
                roster("R-001", "张三", "3301**********0011", "研发部", "入职体检套餐", 1, "入职体检套餐"),
                roster("R-002", "李四", "3301**********0022", "市场部", "入职体检套餐", 1, "入职体检套餐"),
                roster("R-003", "王五", "3301**********0033", "财务部", "入职套餐", 3, null))));
        rosters.put("9302", new CopyOnWriteArrayList<>(List.of(
                roster("R-101", "赵六", "3301**********0101", "生产部", "职业健康检查套餐", 1, "职业健康检查套餐"),
                roster("R-102", "钱七", "3301**********0102", "生产部", "职业病套餐", 3, null))));
        rosters.put("9303", new CopyOnWriteArrayList<>());
    }

    private Map<String, Object> contract(long id, String no, String name, long companyId,
                                         String companyName, String start, String end,
                                         int status, String examType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(id));
        m.put("contractNo", no);
        m.put("contractName", name);
        m.put("companyId", String.valueOf(companyId));
        m.put("companyName", companyName);
        m.put("startDate", start);
        m.put("endDate", end);
        m.put("status", status);
        m.put("statusName", status == 1 ? "启用" : status == 2 ? "冻结" : "作废");
        m.put("examType", examType);
        return m;
    }

    private Map<String, Object> pkg(long id, String name, String examType, double price, int scope) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(id));
        m.put("packageName", name);
        m.put("examType", examType);
        m.put("price", price);
        m.put("shareScope", scope);
        return m;
    }

    private Map<String, Object> roster(String id, String name, String card, String dept,
                                       String pkgName, int matchStatus, Object matchedId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("idCard", card);
        m.put("deptName", dept);
        m.put("packageName", pkgName);
        m.put("matchStatus", matchStatus);
        m.put("matchStatusName", matchStatus == 1 ? "自动匹配" : matchStatus == 2 ? "手工配对" : "待配对");
        m.put("matchedPackageId", matchedId);
        m.put("archiveNo", "DA" + id.replace("R-", ""));
        m.put("matchUserName", null);
        m.put("matchTime", null);
        return m;
    }

    private void initFilterConfig() {
        Set<String> global = new HashSet<>(List.of("selection", "index", "actions", "operation"));
        filterDisabled.put("*", global);
    }
}
