package com.hms.admin.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * AI 能力 · 报告辅助解读（P2-5）。
 *
 * <p>口径：<b>不猜、不编</b>。解读的每一条都来自本次真实报告材料 —— 总检结论
 * {@code general_check_diagnosis}（report_flag=1）、科室阳性结果 {@code dept_result_record}
 * （positive_flag=A/B，同项目取最大轮次）、危急值 {@code pe_critical_value}；
 * 通俗解释与建议来自可维护的知识表 {@code ai_interpret_rule}（按关键词命中），
 * 未命中规则时只做「如实复述 + 通用建议」，绝不虚构病因。</p>
 *
 * <p>生成方式记为 {@code source}：默认 {@code RULE}（规则引擎）。若配置了
 * {@code hms.ai.llm.url}，则把结构化材料交给外部大模型做自然语言润色，失败自动回落规则，
 * 不因外网不可用而影响功能。</p>
 *
 * @author hms
 */
@Service
public class AiInterpretService {

    private static final Logger log = LoggerFactory.getLogger(AiInterpretService.class);

    /** 规则版本号，写进任务的 model 字段，便于回溯是哪版规则生成的。 */
    public static final String RULE_VERSION = "rule-2027.01";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 外部大模型网关（可选，OpenAI 兼容 chat/completions）。为空则纯规则。 */
    @Value("${hms.ai.llm.url:}")
    private String llmUrl;

    @Value("${hms.ai.llm.key:}")
    private String llmKey;

    @Value("${hms.ai.llm.model:hms-assist}")
    private String llmModel;

    @Value("${hms.ai.llm.timeout-ms:4000}")
    private long llmTimeoutMs;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public AiInterpretService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /* ===================== 知识条目 ===================== */

    /**
     * 内置解读规则：key = 关键词，value = {category, title, explain, cause, advice, lifestyle, risk}。
     *
     * <p>只放「常见且结论里高频出现」的条目；命中顺序按 sort_no（数组下标 × 10），
     * 长关键词排在前面，避免「血压偏高」被「血压」抢走。</p>
     */
    private static final String[][] SEED_RULES = {
            // 关键词, 归类, 标题, 通俗解释, 常见原因, 复查与就医建议, 生活方式, 风险(1/2/3)
            {"危急", "危急", "危急值", "本次检查出现需要立即处理的异常值，已按危急值流程单独告知。",
                    "该项指标显著偏离参考范围。", "请按已告知的时间尽快到相应专科就诊，不要等年度复查。",
                    "就诊前避免剧烈运动与饮酒，带好本次报告。", "3"},
            {"血压偏高", "心血管", "血压偏高", "收缩压或舒张压高于正常范围，提示血管承受的压力偏大。",
                    "盐摄入多、体重超标、精神紧张、睡眠不足、遗传等。",
                    "先在安静状态下连测 3 天（每天早晚各一次）并记录，仍高于 140/90 请到心内科就诊；本次不急于用药判断。",
                    "每日食盐少于 5 克，减少腌制与外卖，保证 7 小时睡眠，每周 150 分钟中等强度运动。", "2"},
            {"高血压", "心血管", "血压偏高", "收缩压或舒张压高于正常范围，提示血管承受的压力偏大。",
                    "盐摄入多、体重超标、精神紧张、睡眠不足、遗传等。",
                    "先在安静状态下连测 3 天（每天早晚各一次）并记录，仍高于 140/90 请到心内科就诊。",
                    "每日食盐少于 5 克，减少腌制与外卖，保证 7 小时睡眠。", "2"},
            {"血压", "心血管", "血压偏高", "收缩压或舒张压高于正常范围，提示血管承受的压力偏大。",
                    "盐摄入多、体重超标、精神紧张、睡眠不足、遗传等。",
                    "先在安静状态下连测 3 天（每天早晚各一次）并记录，仍高于 140/90 请到心内科就诊。",
                    "每日食盐少于 5 克，减少腌制与外卖，保证 7 小时睡眠。", "2"},
            {"收缩压", "心血管", "血压偏高", "收缩压高于正常范围，提示血管承受的压力偏大。",
                    "盐摄入多、体重超标、精神紧张、睡眠不足、遗传等。",
                    "安静状态下复测血压并记录，持续高于 140 请到心内科就诊。",
                    "限盐、控制体重、规律有氧运动。", "2"},
            {"血糖", "代谢", "血糖异常", "空腹血糖高于参考上限，提示糖代谢调节能力下降。",
                    "体重超标、主食精细、缺乏运动、家族史、近期应激或感染。",
                    "复查空腹血糖 + 糖化血红蛋白；空腹≥7.0 或糖化≥6.5% 建议内分泌科就诊明确。",
                    "主食减量并换粗粮，餐后散步 20 分钟，减少含糖饮料。", "2"},
            {"糖化", "代谢", "糖化血红蛋白偏高", "反映近 2~3 个月平均血糖水平，偏高说明长期血糖控制不理想。",
                    "长期高糖高碳水饮食、胰岛素抵抗。", "建议内分泌科评估，3 个月后复查糖化血红蛋白。",
                    "控制总热量，规律运动，监测餐后血糖。", "2"},
            {"甘油三酯", "代谢", "甘油三酯偏高", "血液中甘油三酯升高，与饮食、饮酒和体重关系密切。",
                    "高油高糖饮食、饮酒、肥胖、运动少。",
                    "清淡饮食 2~4 周后复查血脂；若仍高或合并胆固醇异常，到心内科/内分泌科评估。",
                    "戒酒，少吃油炸与甜食，每周有氧运动 3~5 次。", "2"},
            {"胆固醇", "代谢", "胆固醇偏高", "血胆固醇偏高，长期会加速动脉粥样硬化。",
                    "动物脂肪摄入多、遗传、甲状腺功能低下等。",
                    "复查血脂四项，必要时做颈动脉超声；合并血压/血糖异常者建议心内科评估。",
                    "减少动物内脏、蛋黄、肥肉，增加膳食纤维与深海鱼。", "2"},
            {"血脂", "代谢", "血脂异常", "血脂某一项或多项超出参考范围。",
                    "饮食结构、体重、运动量、遗传。", "复查血脂四项，结合颈动脉超声判断血管风险。",
                    "控制油脂总量，增加蔬菜与全谷物，规律运动。", "2"},
            {"尿酸", "代谢", "尿酸偏高", "血尿酸升高，长期可沉积在关节与肾脏。",
                    "高嘌呤饮食（海鲜、内脏、浓肉汤）、饮酒、肥胖、肾功能下降。",
                    "复查血尿酸；若有关节红肿热痛请风湿免疫科就诊；持续>540μmol/L 建议专科评估。",
                    "少喝啤酒与含糖饮料，限制海鲜内脏，每天饮水 2000ml 以上。", "2"},
            {"转氨酶", "肝胆", "转氨酶升高", "肝细胞受损时释放到血液中的酶升高，提示肝脏有炎症或损伤。",
                    "脂肪肝、饮酒、药物、病毒性肝炎、熬夜劳累。",
                    "复查肝功能，加做乙肝/丙肝标志物与腹部超声；ALT 超过上限 2 倍请消化内科就诊。",
                    "严格戒酒，避免乱用保健品与止痛药，规律作息。", "2"},
            {"肝功能", "肝胆", "肝功能异常", "肝脏相关指标超出参考范围，提示肝脏代谢或合成功能受影响。",
                    "脂肪肝、饮酒、药物、病毒性肝炎。", "复查肝功能 + 腹部超声 + 肝炎标志物；持续异常到消化内科就诊。",
                    "戒酒，控制体重，慎用伤肝药物。", "2"},
            {"脂肪肝", "肝胆", "脂肪肝", "肝细胞内脂肪堆积过多，早期可逆。",
                    "体重超标、高脂高糖饮食、饮酒、久坐。",
                    "做腹部超声与肝功能评估；轻中度以生活方式干预为主，3~6 个月复查。",
                    "减重 5%~10%、戒酒、每周运动 150 分钟以上。", "2"},
            {"谷丙", "肝胆", "谷丙转氨酶升高", "反映肝细胞损伤的敏感指标。",
                    "脂肪肝、饮酒、药物、劳累。", "复查肝功能，避免在复查前饮酒熬夜。",
                    "戒酒、规律作息、控制体重。", "2"},
            {"胆红素", "肝胆", "胆红素偏高", "红细胞破坏或胆道排泄不畅时可升高。",
                    "溶血、胆道结石、肝细胞损伤、剧烈运动后。", "复查肝功能与腹部超声，明显升高或伴黄疸请及时就诊。",
                    "避免空腹过久与剧烈运动后立即抽血。", "2"},
            {"甲状腺结节", "内分泌", "甲状腺结节", "甲状腺内出现局灶性团块，绝大多数为良性。",
                    "碘摄入异常、遗传、年龄增长、放射线接触。",
                    "按超声 TI-RADS 分级随访：3 类 6~12 个月复查，4 类以上到甲状腺外科/内分泌科评估。",
                    "正常碘盐饮食，不必刻意忌碘或大量补碘，避免颈部不必要的放射检查。", "2"},
            {"甲状腺", "内分泌", "甲状腺功能或形态异常", "甲状腺相关检查提示功能或结构改变。",
                    "自身免疫、碘摄入异常、炎症。", "复查甲功五项与甲状腺超声，异常到内分泌科就诊。",
                    "规律作息，避免长期高压力状态。", "2"},
            {"TSH", "内分泌", "促甲状腺激素异常", "垂体调节甲状腺的指标，升高多提示甲状腺功能减退倾向。",
                    "桥本甲状腺炎、碘摄入异常、药物。", "复查甲功五项 + 甲状腺抗体；TSH 明显升高到内分泌科就诊。",
                    "正常饮食，避免自行补碘或忌碘。", "2"},
            {"贫血", "血液", "贫血", "血红蛋白低于参考下限，携氧能力下降，容易乏力头晕。",
                    "缺铁、慢性失血（胃溃疡、月经量多）、营养不足、慢性病。",
                    "复查血常规 + 铁代谢；男性或绝经后女性贫血需查消化道隐血，必要时消化科就诊。",
                    "增加红肉、动物肝脏、深绿叶菜，搭配维生素 C 促进铁吸收。", "2"},
            {"血红蛋白", "血液", "血红蛋白偏低", "血红蛋白低于参考下限，提示贫血可能。",
                    "缺铁、失血、营养不足。", "复查血常规与铁代谢，查找失血原因。",
                    "补充含铁食物，避免浓茶咖啡与餐同服。", "2"},
            {"血常规异常", "血液", "血常规异常", "血常规中有一项或多项指标超出参考范围，常见于感染、贫血、血液系统或近期用药影响。",
                    "近期感染或发热、缺铁、药物影响、剧烈运动后采血、血液系统疾病。",
                    "1~2 周后复查血常规（空腹、安静状态采血）；持续异常请血液科就诊并带本次报告。",
                    "近期清淡饮食、避免熬夜与剧烈运动，复查前不要空腹过久。", "2"},
            {"胸部DR", "影像", "胸部 X 线异常", "胸部 X 线片发现异常影像（如纹理增多、结节影、陈旧灶等），需结合 CT 进一步明确。",
                    "既往感染遗留、吸烟与粉尘暴露、炎症、早期占位。",
                    "建议做低剂量胸部 CT 复核（DR 分辨率有限，不能仅凭 X 线定性），有咳嗽咯血请呼吸科就诊。",
                    "戒烟、减少粉尘与油烟暴露，CT 复查尽量用同一设备便于对比。", "2"},
            {"氨基转移酶", "肝胆", "转氨酶升高", "肝细胞受损时释放到血液中的酶升高，提示肝脏有炎症或损伤。",
                    "脂肪肝、饮酒、药物、病毒性肝炎、熬夜劳累。",
                    "复查肝功能，加做乙肝/丙肝标志物与腹部超声；ALT 超过上限 2 倍请消化内科就诊。",
                    "严格戒酒，避免乱用保健品与止痛药，规律作息。", "2"},
            {"白细胞", "血液", "白细胞异常", "白细胞升高或降低，可能与感染、炎症或药物有关。",
                    "近期感染、应激、药物、血液系统疾病。", "1~2 周后复查血常规；持续异常或伴发热请血液科就诊。",
                    "注意休息，避免劳累与受凉。", "2"},
            {"血小板", "血液", "血小板异常", "血小板参与凝血，过高或过低都需关注。",
                    "感染、药物、免疫因素、脾功能。", "复查血常规，明显异常请血液科就诊。",
                    "避免自行服用影响凝血的药物。", "2"},
            {"尿蛋白", "泌尿", "尿蛋白阳性", "尿中出现蛋白，可能提示肾脏滤过功能受影响。",
                    "剧烈运动后、发热、泌尿系感染、早期肾损伤。",
                    "复查尿常规（晨尿）与尿微量白蛋白；持续阳性请肾内科就诊。",
                    "避免高盐高蛋白饮食，控制血压血糖。", "2"},
            {"尿常规", "泌尿", "尿常规异常", "尿液中出现蛋白、红细胞或白细胞等异常成分。",
                    "泌尿系感染、结石、肾脏疾病、运动后。", "复查晨尿常规 + 泌尿系超声，有症状者及时就诊。",
                    "多饮水，勤排尿，注意会阴清洁。", "2"},
            {"肾结石", "泌尿", "肾结石", "肾脏内形成结晶团块，小结石可自行排出。",
                    "饮水少、高草酸高嘌呤饮食、代谢异常。", "复查泌尿系超声；绞痛、血尿或>6mm 请泌尿外科评估。",
                    "每天饮水 2000ml 以上，限制菠菜、浓茶与高嘌呤食物。", "2"},
            {"心电图", "心血管", "心电图异常", "心电活动出现偏离正常的表现，需结合症状判断。",
                    "心肌缺血、心律失常、电解质紊乱、情绪紧张。",
                    "复查心电图（必要时 24 小时动态心电图）与心脏超声；有胸闷胸痛请立即就诊。",
                    "避免熬夜与剧烈情绪波动，戒烟限酒。", "2"},
            {"ST-T", "心血管", "ST-T 改变", "心电图提示心肌复极异常，可能与缺血、劳累或电解质有关。",
                    "心肌缺血、劳累、电解质紊乱。", "结合症状复查心电图与心脏超声，必要时心内科评估。",
                    "规律作息，控制血压血脂。", "2"},
            {"颈动脉", "心血管", "颈动脉斑块/内中膜增厚", "颈部大血管出现动脉硬化表现，是全身血管状态的窗口。",
                    "高血压、高血脂、吸烟、年龄增长。", "复查颈动脉超声，同时评估血脂与血压，必要时心内科/神经内科随访。",
                    "戒烟、控制血脂血压、增加有氧运动。", "2"},
            {"结节", "影像", "影像结节", "影像检查发现结节影，多数为良性，需按大小形态随访。",
                    "炎症后改变、良性增生、早期肿瘤。", "按报告标注的分级与大小随访（肺结节多按 6~12 个月复查薄层 CT）。",
                    "戒烟、避免粉尘暴露，复查尽量用同一设备同类切面。", "2"},
            {"肺结节", "影像", "肺结节", "肺部影像发现小结节，绝大多数为良性。",
                    "既往感染、粉尘、吸烟。", "按报告建议复查薄层 CT，多数 6~12 个月；有增大或形态变化需胸外科评估。",
                    "戒烟，减少油烟与粉尘暴露。", "2"},
            {"乳腺", "影像", "乳腺增生/结节", "乳腺结构出现增生或结节样改变，多为良性。",
                    "激素水平波动、情绪压力、遗传。", "按 BI-RADS 分级随访，3 类 6 个月复查超声。",
                    "规律作息，减少高脂饮食与含雌激素保健品。", "2"},
            {"幽门", "消化", "幽门螺杆菌阳性", "胃内存在幽门螺杆菌感染，与胃炎、溃疡相关。",
                    "共餐、卫生习惯、家庭聚集。", "到消化内科评估是否根除治疗（四联方案），治疗后 4 周复查呼气试验。",
                    "分餐公筷，饭前便后洗手，家属可同步筛查。", "2"},
            {"BMI", "代谢", "体重超标", "体重指数超出正常范围，是多种慢病的共同基础。",
                    "能量摄入大于消耗、运动不足。", "按每月减 1~2 公斤设定目标，3 个月复查体重与腰围。",
                    "控制总热量，每周 150 分钟有氧 + 2 次力量训练。", "1"},
            {"超重", "代谢", "体重超标", "体重指数超出正常范围，是多种慢病的共同基础。",
                    "能量摄入大于消耗、运动不足。", "3 个月复查体重、腰围与血脂血糖。",
                    "控制总热量，规律运动。", "1"},
            {"肥胖", "代谢", "体重超标", "体重指数超出正常范围，是多种慢病的共同基础。",
                    "能量摄入大于消耗、运动不足、遗传。", "建议营养科/内分泌科评估，3 个月复查代谢指标。",
                    "控制总热量，规律运动，保证睡眠。", "2"},
            {"骨密度", "骨骼", "骨密度减低", "骨量低于同龄正常水平，提示骨质疏松风险。",
                    "年龄、绝经、日照不足、钙与维生素 D 摄入不足、久坐。",
                    "复查骨密度（DXA），必要时到骨质疏松门诊评估。",
                    "每天日照 20 分钟，补充钙与维生素 D，做负重运动。", "1"},
            {"听力", "五官", "听力异常", "纯音听阈检查出现高频或语频听阈提高。",
                    "噪声暴露、年龄、耳毒性药物、耳部疾病。", "复查纯音测听；职业噪声暴露者需按 GBZ 188 安排复查。",
                    "远离噪声源，佩戴护耳器，避免长时间戴耳机。", "2"},
            {"视力", "五官", "视力异常", "裸眼或矫正视力低于正常。",
                    "屈光不正、视疲劳、眼部疾病。", "到眼科验光与眼底检查。",
                    "减少连续近距离用眼，每 40 分钟远眺。", "1"},
            {"HPV", "妇科", "HPV 阳性", "检测到人乳头瘤病毒感染，多数可自行清除。",
                    "性传播、免疫状态。", "结合 TCT 结果评估：TCT 正常者 12 个月复查，异常者阴道镜。",
                    "规律作息，接种 HPV 疫苗仍可获益。", "2"},
            {"宫颈", "妇科", "宫颈细胞学异常", "宫颈细胞出现形态改变，需进一步分级评估。",
                    "HPV 感染、炎症。", "按 TCT 结果做阴道镜或 6~12 个月复查。",
                    "定期筛查，注意个人卫生。", "2"},
            {"前列腺", "泌尿", "前列腺增生/钙化", "前列腺体积增大或出现钙化灶，中老年常见。",
                    "年龄增长、激素水平。", "复查前列腺超声 + PSA；排尿困难明显请泌尿外科就诊。",
                    "避免久坐与憋尿，减少辛辣与饮酒。", "1"},
            {"心电图窦性", "心血管", "窦性心律", "属于正常心律表现，无需处理。",
                    "—", "年度体检复查即可。", "保持规律作息。", "1"},
    };

    /** 启用中的规则（60 秒缓存，改规则后自动生效）。 */
    private volatile List<Map<String, Object>> ruleCache;
    private volatile long ruleLoadedAt;

    /**
     * 读取启用规则（带 60 秒缓存）。
     *
     * @return 规则列表，含 keyword/category/title/explain/cause/advice/lifestyle/riskLevel
     */
    public List<Map<String, Object>> rules() {
        List<Map<String, Object>> c = ruleCache;
        if (c != null && System.currentTimeMillis() - ruleLoadedAt < 60_000L) {
            return c;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            list = jdbc.queryForList(
                    "SELECT rule_id AS ruleId, keyword, match_type AS matchType, category, title,"
                            + " explain_text AS explainText, cause, advice, lifestyle, risk_level AS riskLevel,"
                            + " status_flag AS statusFlag, sort_no AS sortNo"
                            + " FROM ai_interpret_rule WHERE status_flag = 1 ORDER BY sort_no, rule_id");
        } catch (Exception e) {
            log.warn("读取解读规则失败：{}", e.getMessage());
        }
        ruleCache = list;
        ruleLoadedAt = System.currentTimeMillis();
        return list;
    }

    /** 清规则缓存（规则维护后调用）。 */
    public void clearRuleCache() {
        ruleCache = null;
    }

    /** 规则维护：新增或更新一条。 */
    public Map<String, Object> saveRule(Map<String, Object> body) {
        Object id = body.get("ruleId");
        String keyword = str(body.get("keyword"));
        if (keyword.isBlank()) {
            throw new IllegalArgumentException("关键词不能为空");
        }
        String category = str(body.get("category"));
        String title = str(body.get("title"));
        String explain = str(body.get("explain"));
        String cause = str(body.get("cause"));
        String advice = str(body.get("advice"));
        String lifestyle = str(body.get("lifestyle"));
        int risk = intOf(body.get("riskLevel"), 1);
        int status = intOf(body.get("statusFlag"), 1);
        int sortNo = intOf(body.get("sortNo"), 500);
        if (id == null || str(id).isBlank()) {
            jdbc.update("INSERT INTO ai_interpret_rule (keyword, match_type, category, title, explain_text, cause,"
                            + " advice, lifestyle, risk_level, status_flag, sort_no)"
                            + " VALUES (?,1,?,?,?,?,?,?,?,?,?)",
                    keyword, category, title, explain, cause, advice, lifestyle, risk, status, sortNo);
            Map<String, Object> one = one("SELECT MAX(rule_id) AS id FROM ai_interpret_rule");
            clearRuleCache();
            return Map.of("ruleId", one.get("id"), "created", true);
        }
        jdbc.update("UPDATE ai_interpret_rule SET keyword=?, category=?, title=?, explain_text=?, cause=?,"
                        + " advice=?, lifestyle=?, risk_level=?, status_flag=?, sort_no=? WHERE rule_id=?",
                keyword, category, title, explain, cause, advice, lifestyle, risk, status, sortNo,
                longOf(id));
        clearRuleCache();
        return Map.of("ruleId", id, "created", false);
    }

    /** 规则维护：停用/启用/删除。 */
    public boolean toggleRule(long ruleId, int status) {
        int n = jdbc.update("UPDATE ai_interpret_rule SET status_flag=? WHERE rule_id=?", status, ruleId);
        clearRuleCache();
        return n > 0;
    }

    /** 规则种子：表为空时写入内置条目（幂等，只在空表时执行）。 */
    public int seedRules() {
        Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM ai_interpret_rule", Integer.class);
        if (cnt != null && cnt > 0) {
            return 0;
        }
        int seq = 10;
        for (String[] r : SEED_RULES) {
            jdbc.update("INSERT INTO ai_interpret_rule (keyword, match_type, category, title, explain_text, cause,"
                            + " advice, lifestyle, risk_level, status_flag, sort_no)"
                            + " VALUES (?,1,?,?,?,?,?,?,?,1,?)",
                    r[0], r[1], r[2], r[3], r[4], r[5], r[6], Integer.parseInt(r[7]), seq);
            seq += 10;
        }
        clearRuleCache();
        log.info("AI 解读规则种子已写入：{} 条", SEED_RULES.length);
        return SEED_RULES.length;
    }

    /* ===================== 选人与原始材料 ===================== */

    /**
     * 可解读人员检索：只列「已有总检结论」的人，避免点进去空白。
     *
     * @param keyword 体检号 / 姓名 / 单位，可空
     * @param limit   条数上限
     * @return 人员列表，含 diagCnt / highStar / interpreted（是否已生成过解读）
     */
    public List<Map<String, Object>> candidates(String keyword, int limit) {
        String kw = keyword == null ? "" : keyword.trim();
        String like = "%" + kw + "%";
        String sql = "SELECT p.pe_no AS peNo, p.name AS name, p.sex_name AS sexName, p.age AS age,"
                + " p.work_unit AS unitName, p.unit_package_name AS pkgName, p.exam_date AS examDate,"
                + " p.person_status AS personStatus,"
                + " COUNT(d.id) AS diagCnt,"
                + " SUM(CASE WHEN d.star >= 2 THEN 1 ELSE 0 END) AS highStar,"
                + " (SELECT COUNT(*) FROM ai_interpret_task t WHERE t.pe_no = p.pe_no) AS interpreted"
                + " FROM pe_person p"
                + " JOIN general_check_diagnosis d ON d.visit_no = p.pe_no AND d.report_flag = 1"
                + " WHERE p.is_deleted = 0"
                + (kw.isEmpty() ? "" : " AND (p.pe_no LIKE ? OR p.name LIKE ? OR p.work_unit LIKE ?)")
                + " GROUP BY p.pe_no, p.name, p.sex_name, p.age, p.work_unit, p.unit_package_name,"
                + " p.exam_date, p.person_status"
                + " ORDER BY p.exam_date DESC, diagCnt DESC LIMIT ?";
        List<Object> args = new ArrayList<>();
        if (!kw.isEmpty()) {
            args.add(like);
            args.add(like);
            args.add(like);
        }
        args.add(Math.max(1, Math.min(limit, 200)));
        try {
            return jdbc.queryForList(sql, args.toArray());
        } catch (Exception e) {
            log.warn("检索可解读人员失败：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 组装原始材料（不生成解读，给页面预览用）。
     *
     * @param peNo 体检号
     * @return person / diags / positives / criticals / history
     */
    public Map<String, Object> detail(String peNo) {
        Map<String, Object> person = one("SELECT p.pe_no AS peNo, p.name AS name, p.sex_flag AS sexFlag,"
                + " p.sex_name AS sexName, p.age AS age, p.id_card_no AS idCardNo, p.phone AS phone,"
                + " p.work_unit AS unitName, p.dept_name AS deptName, p.unit_package_name AS pkgName,"
                + " p.other_package_name AS otherPkgName, p.exam_date AS examDate, p.chief_date AS chiefDate,"
                + " p.audit_date AS auditDate, p.person_status AS personStatus,"
                + " p.report_status_name AS reportStatusName, p.exam_stage AS examStage,"
                + " p.hazard_factors AS hazardFactors"
                + " FROM pe_person p WHERE p.is_deleted = 0 AND p.pe_no = ? LIMIT 1", peNo);
        Map<String, Object> out = new LinkedHashMap<>();
        if (person.isEmpty()) {
            out.put("found", false);
            out.put("message", "未找到体检号 " + peNo);
            return out;
        }
        List<Map<String, Object>> diags = jdbc.queryForList(
                "SELECT id AS id, diag_code AS diagCode, diag_name AS diagName, suggestion,"
                        + " dept_name AS deptName, star, sort_no AS sortNo, top_flag AS topFlag,"
                        + " bottom_flag AS bottomFlag, source"
                        + " FROM general_check_diagnosis WHERE visit_no = ? AND report_flag = 1"
                        + " ORDER BY top_flag DESC, star DESC, sort_no, id", peNo);
        List<Map<String, Object>> positives = positives(peNo);
        List<Map<String, Object>> criticals = criticals(peNo);
        List<Map<String, Object>> history = jdbc.queryForList(
                "SELECT task_id AS taskId, task_no AS taskNo, risk_level AS riskLevel, risk_label AS riskLabel,"
                        + " summary, source, operator, created_at AS createdAt"
                        + " FROM ai_interpret_task WHERE pe_no = ? ORDER BY task_id DESC LIMIT 5", peNo);
        out.put("found", true);
        out.put("person", person);
        out.put("diags", diags);
        out.put("positives", positives);
        out.put("criticals", criticals);
        out.put("history", history);
        out.put("ruleCount", rules().size());
        out.put("llmConfigured", !str(llmUrl).isBlank());
        return out;
    }

    /** 科室阳性结果：同项目取最大轮次，避免多轮录入重复。 */
    private List<Map<String, Object>> positives(String peNo) {
        try {
            return jdbc.queryForList(
                    "SELECT r.visit_no AS visitNo, r.dept_name AS deptName, r.combo_name AS comboName,"
                            + " r.item_code AS itemCode, r.item_name AS itemName, r.raw_text AS rawText,"
                            + " r.unit, r.ref_range AS refRange, r.abnormal, r.positive_flag AS positiveFlag,"
                            + " r.round_no AS roundNo"
                            + " FROM dept_result_record r"
                            + " JOIN (SELECT item_name, MAX(round_no) AS mr FROM dept_result_record"
                            + "       WHERE visit_no = ? GROUP BY item_name) t"
                            + "   ON t.item_name = r.item_name AND t.mr = r.round_no"
                            + " WHERE r.visit_no = ? AND r.positive_flag IN ('A','B')"
                            + " ORDER BY FIELD(r.positive_flag,'A','B'), r.dept_name LIMIT 60", peNo, peNo);
        } catch (Exception e) {
            log.warn("读取阳性结果失败：{}", e.getMessage());
            return List.of();
        }
    }

    /** 危急值（P0-3 表）。 */
    private List<Map<String, Object>> criticals(String peNo) {
        try {
            return jdbc.queryForList(
                    "SELECT critical_no AS criticalNo, item_name AS itemName, result_value AS resultValue,"
                            + " unit, ref_range AS refRange, critical_level AS criticalLevel, status,"
                            + " found_at AS foundAt, notify_at AS notifyAt"
                            + " FROM pe_critical_value WHERE visit_no = ? AND is_deleted = 0"
                            + " ORDER BY found_at DESC LIMIT 20", peNo);
        } catch (Exception e) {
            log.warn("读取危急值失败：{}", e.getMessage());
            return List.of();
        }
    }

    /* ===================== 生成解读 ===================== */

    /**
     * 生成一份解读并入库。
     *
     * @param peNo     体检号
     * @param operator 生成人
     * @return 解读任务（含 sections / advice）
     */
    public Map<String, Object> interpret(String peNo, String operator) {
        long begin = System.currentTimeMillis();
        Map<String, Object> d = detail(peNo);
        if (!Boolean.TRUE.equals(d.get("found"))) {
            throw new IllegalArgumentException("未找到体检号 " + peNo);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> person = (Map<String, Object>) d.get("person");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diags = (List<Map<String, Object>>) d.get("diags");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> positives = (List<Map<String, Object>>) d.get("positives");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> criticals = (List<Map<String, Object>>) d.get("criticals");

        if (diags.isEmpty() && positives.isEmpty() && criticals.isEmpty()) {
            throw new IllegalStateException("该体检号还没有总检结论与阳性结果，暂不生成解读");
        }

        List<Map<String, Object>> ruleList = rules();

        // 1) 诊断逐条配规则
        List<Map<String, Object>> items = new ArrayList<>();
        int score = 0;
        Set<String> hitTitles = new LinkedHashSet<>();
        for (Map<String, Object> dg : diags) {
            String name = str(dg.get("diagName"));
            Map<String, Object> rule = matchRule(ruleList, name);
            int star = intOf(dg.get("star"), 0);
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("kind", "DIAG");
            it.put("diagName", name);
            it.put("deptName", dg.get("deptName"));
            it.put("star", star);
            it.put("suggestion", dg.get("suggestion"));
            if (rule == null) {
                it.put("hitRule", false);
                it.put("category", deptCategory(str(dg.get("deptName"))));
                it.put("title", name);
                it.put("explain", "本次报告已将「" + name + "」列入结论，说明该检查发现了超出正常范围的客观表现。");
                it.put("cause", "");
                it.put("advice", "结合该项检查的原始报告与建议随访时间安排复查；如伴明显不适请及时就诊。");
                it.put("lifestyle", "");
                it.put("riskLevel", star >= 2 ? 3 : star == 1 ? 2 : 1);
                hitTitles.add(name);
            } else {
                it.put("hitRule", true);
                it.put("category", rule.get("category"));
                it.put("title", rule.get("title"));
                it.put("explain", rule.get("explainText"));
                it.put("cause", rule.get("cause"));
                it.put("advice", rule.get("advice"));
                it.put("lifestyle", rule.get("lifestyle"));
                it.put("riskLevel", rule.get("riskLevel"));
                hitTitles.add(str(rule.get("title")));
            }
            items.add(it);
            score += star >= 3 ? 3 : star >= 2 ? 2 : star >= 1 ? 1 : 0;
        }

        // 2) 阳性结果（没被诊断覆盖的项目单独成条，避免漏项）
        Set<String> diagWords = new LinkedHashSet<>();
        for (Map<String, Object> dg : diags) {
            diagWords.add(norm(str(dg.get("diagName"))));
        }
        for (Map<String, Object> pz : positives) {
            String itemName = str(pz.get("itemName"));
            String combo = str(pz.get("comboName"));
            // 已经在诊断里体现过的项不再单列（诊断名与项目名互为子串即视为覆盖）
            boolean covered = false;
            for (String w : diagWords) {
                if (!w.isEmpty() && (w.contains(norm(itemName)) || norm(itemName).contains(w))) {
                    covered = true;
                    break;
                }
            }
            if (covered) {
                continue;
            }
            Map<String, Object> rule = matchRule(ruleList, combo + " " + itemName);
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("kind", "RESULT");
            it.put("itemName", itemName);
            it.put("comboName", combo);
            it.put("deptName", pz.get("deptName"));
            it.put("value", pz.get("rawText"));
            it.put("unit", pz.get("unit"));
            it.put("refRange", pz.get("refRange"));
            it.put("positiveFlag", pz.get("positiveFlag"));
            if (rule != null) {
                it.put("hitRule", true);
                it.put("category", rule.get("category"));
                it.put("title", rule.get("title"));
                it.put("explain", rule.get("explainText"));
                it.put("cause", rule.get("cause"));
                it.put("advice", rule.get("advice"));
                it.put("lifestyle", rule.get("lifestyle"));
                it.put("riskLevel", rule.get("riskLevel"));
                hitTitles.add(str(rule.get("title")));
            } else {
                it.put("hitRule", false);
                it.put("category", deptCategory(str(pz.get("deptName"))));
                it.put("title", itemName);
                if (isImaging(str(pz.get("deptName")), itemName, combo)) {
                    it.put("explain", "该项影像检查提示异常，具体所见以该项目影像报告为准；本解读不复述影像描述，避免误差。");
                    it.put("unit", "");
                    it.put("refRange", "");
                } else {
                    it.put("explain", "该项结果标记为「" + str(pz.get("positiveFlag")) + "」级异常，"
                            + "结果 " + str(pz.get("rawText")) + (str(pz.get("unit")).isBlank() ? "" : " " + str(pz.get("unit")))
                            + (str(pz.get("refRange")).isBlank() ? "" : "（参考 " + str(pz.get("refRange")) + "）") + "。");
                }
                it.put("cause", "");
                it.put("advice", "复查该项并结合临床症状判断，持续异常请到相关专科就诊。");
                it.put("lifestyle", "");
                it.put("riskLevel", "A".equals(str(pz.get("positiveFlag"))) ? 3 : 2);
            }
            items.add(it);
            score += "A".equals(str(pz.get("positiveFlag"))) ? 2 : 1;
            if (items.size() >= 40) {
                break;
            }
        }

        // 3) 危急值单独提到最前，计入高风险
        for (Map<String, Object> cv : criticals) {
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("kind", "CRITICAL");
            it.put("hitRule", true);
            it.put("category", "危急");
            it.put("title", "危急值 · " + str(cv.get("itemName")));
            it.put("itemName", cv.get("itemName"));
            it.put("value", cv.get("resultValue"));
            it.put("unit", cv.get("unit"));
            it.put("refRange", cv.get("refRange"));
            it.put("positiveFlag", cv.get("criticalLevel"));
            it.put("explain", "该项结果达到危急值（" + str(cv.get("criticalLevel")) + " 级），已按危急值流程单独告知，需优先处理。");
            it.put("cause", "");
            it.put("advice", "按告知的时间尽快就诊，不要等待年度复查。");
            it.put("lifestyle", "");
            it.put("riskLevel", 3);
            items.add(0, it);
            score += 3;
        }

        // 4) 分组
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> it : items) {
            String cat = str(it.get("category"));
            grouped.computeIfAbsent(cat.isBlank() ? "其他" : cat, k -> new ArrayList<>()).add(it);
        }
        List<Map<String, Object>> sections = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : grouped.entrySet()) {
            List<Map<String, Object>> its = e.getValue();
            its.sort(Comparator.comparingInt((Map<String, Object> m) -> -intOf(m.get("riskLevel"), 1)));
            int maxRisk = its.stream().mapToInt(m -> intOf(m.get("riskLevel"), 1)).max().orElse(1);
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("category", e.getKey());
            sec.put("riskLevel", maxRisk);
            sec.put("count", its.size());
            sec.put("items", its);
            sections.add(sec);
        }
        sections.sort(Comparator.comparingInt((Map<String, Object> m) -> -intOf(m.get("riskLevel"), 1)));

        // 5) 风险分级
        int riskLevel = score >= 6 ? 3 : score >= 3 ? 2 : 1;
        String riskLabel = riskLevel == 3 ? "重点关注" : riskLevel == 2 ? "需关注" : "基本正常";

        // 6) 建议三块：命中知识条目的建议排前面，通用兜底排后面
        Set<String> recheck = new LinkedHashSet<>();
        Set<String> life = new LinkedHashSet<>();
        List<Map<String, Object>> ordered = new ArrayList<>(items);
        ordered.sort(Comparator.comparingInt((Map<String, Object> m) -> Boolean.TRUE.equals(m.get("hitRule")) ? 0 : 1));
        for (Map<String, Object> it : ordered) {
            String a = str(it.get("advice"));
            String l = str(it.get("lifestyle"));
            if (!a.isBlank() && recheck.size() < 6) {
                recheck.add(a);
            }
            if (!l.isBlank() && life.size() < 4) {
                life.add(l);
            }
        }
        List<String> visit = new ArrayList<>();
        if (!criticals.isEmpty()) {
            visit.add("存在危急值项，请按已告知时间立即就诊（不要等复查）。");
        }
        if (riskLevel == 3) {
            visit.add("本次有多项指标需要跟进，建议 2~4 周内到对应专科门诊复核。");
        } else if (riskLevel == 2) {
            visit.add("建议 1~3 个月内复查相关项目，若复查仍异常再到专科就诊。");
        } else {
            visit.add("暂无需要立即处理的异常，按年度体检节奏复查即可。");
        }
        Map<String, Object> advice = new LinkedHashMap<>();
        advice.put("recheck", new ArrayList<>(recheck));
        advice.put("visit", visit);
        advice.put("lifestyle", new ArrayList<>(life));

        // 7) 总述
        String summary = buildSummary(person, diags, criticals, riskLabel, riskLevel, hitTitles, positives);
        String caveat = "本解读由规则引擎依据本次报告结论与异常结果自动生成，仅供理解报告使用，"
                + "不构成诊断或治疗意见；具体诊疗请以主检医师签署的报告与临床医生意见为准。";

        String source = "RULE";
        String model = RULE_VERSION;
        // 可选：外部大模型润色总述（失败静默回落规则文案）
        if (!str(llmUrl).isBlank()) {
            String llmSummary = tryLlm(summary, person, items);
            if (llmSummary != null && !llmSummary.isBlank()) {
                summary = llmSummary;
                source = "LLM";
                model = str(llmModel);
            }
        }

        int cost = (int) (System.currentTimeMillis() - begin);
        String taskNo = nextTaskNo();
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("diags", diags);
        raw.put("positives", positives);
        raw.put("criticals", criticals);
        String rawJson;
        String secJson;
        String advJson;
        try {
            rawJson = mapper.writeValueAsString(raw);
            secJson = mapper.writeValueAsString(sections);
            advJson = mapper.writeValueAsString(advice);
        } catch (Exception e) {
            throw new IllegalStateException("解读结果序列化失败：" + e.getMessage(), e);
        }

        jdbc.update("INSERT INTO ai_interpret_task (task_no, pe_no, name, sex_name, age, unit_name, pkg_name,"
                        + " exam_date, diag_cnt, positive_cnt, critical_cnt, risk_level, risk_label, summary,"
                        + " sections_json, advice_json, caveat, source, model, cost_ms, raw_json, operator)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                taskNo, peNo, str(person.get("name")), str(person.get("sexName")),
                person.get("age") == null ? null : intOf(person.get("age"), 0),
                str(person.get("unitName")), blankToNull(str(person.get("pkgName"))),
                person.get("examDate"), diags.size(), positives.size(), criticals.size(),
                riskLevel, riskLabel, summary, secJson, advJson, caveat, source, model, cost, rawJson, operator);

        Map<String, Object> saved = one("SELECT task_id AS taskId FROM ai_interpret_task WHERE task_no = ?", taskNo);
        Object taskId = saved.get("taskId");
        Map<String, Object> out = task(taskId);
        out.put("costMs", cost);
        return out;
    }

    /** 一句话总述。 */
    private String buildSummary(Map<String, Object> person, List<Map<String, Object>> diags,
                                List<Map<String, Object>> criticals, String riskLabel, int riskLevel,
                                Set<String> hitTitles, List<Map<String, Object>> positives) {
        String name = str(person.get("name"));
        int total = diags.size();
        StringBuilder sb = new StringBuilder();
        if (!criticals.isEmpty()) {
            sb.append(name).append(" 本次报告含 ").append(criticals.size()).append(" 条危急值，已单独告知，需优先处理；");
        }
        if (total == 0) {
            sb.append(name).append(" 本次报告暂无总检结论，但检出 ").append(positives.size())
                    .append(" 项阳性结果，建议按下列条目复查。");
        } else {
            sb.append(name).append(" 本次报告共 ").append(total).append(" 条总检结论、")
                    .append(positives.size()).append(" 项阳性结果");
            if (!hitTitles.isEmpty()) {
                List<String> top = new ArrayList<>(hitTitles);
                sb.append("，主要包括 ").append(String.join("、", top.subList(0, Math.min(3, top.size()))));
            }
            sb.append("。综合评定：").append(riskLabel).append("。");
            if (riskLevel >= 2) {
                sb.append("建议按下方复查时间落实，并把本次报告带去门诊便于对比。");
            } else {
                sb.append("保持现有生活方式，按年度复查即可。");
            }
        }
        return sb.toString();
    }

    /** 规则匹配：包含匹配，长关键词优先（规则已按 sort_no 排序，种子按长度递减）。 */
    private Map<String, Object> matchRule(List<Map<String, Object>> ruleList, String text) {
        String t = norm(text);
        if (t.isEmpty()) {
            return null;
        }
        for (Map<String, Object> r : ruleList) {
            String kw = norm(str(r.get("keyword")));
            if (kw.isEmpty()) {
                continue;
            }
            if (intOf(r.get("matchType"), 1) == 2) {
                try {
                    if (Pattern.compile(str(r.get("keyword"))).matcher(text).find()) {
                        return r;
                    }
                } catch (Exception ignore) {
                    // 正则写错不影响其它规则
                }
                continue;
            }
            if (t.contains(kw)) {
                return r;
            }
        }
        return null;
    }

    /** 归一：去空白、去括号注释、全角转半角括号。 */
    private static String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("（", "(").replace("）", ")")
                .replaceAll("[（(][^）)]*[）)]", "")
                .replaceAll("\\s+", "")
                .toUpperCase();
    }

    /** 影像类项目：科室或项目名带影像特征时，不把「数值 + 参考区间」当检验结果展示。 */
    private static boolean isImaging(String dept, String itemName, String combo) {
        String d = dept == null ? "" : dept;
        String n = (itemName == null ? "" : itemName) + " " + (combo == null ? "" : combo);
        if (d.contains("影像") || d.contains("放射") || d.contains("B超") || d.contains("超声")) {
            return true;
        }
        return n.matches(".*(CT|MR|MRI|DR|X线|X光|超声|彩超|B超|摄片|造影|内镜|胃镜|肠镜).*");
    }

    /** 科室 → 归类。 */
    private static String deptCategory(String dept) {
        String d = dept == null ? "" : dept;
        if (d.contains("检验") || d.contains("化验")) {
            return "检验";
        }
        if (d.contains("B超") || d.contains("超声") || d.contains("放射") || d.contains("影像")
                || d.contains("CT") || d.contains("X线") || d.contains("核磁")) {
            return "影像";
        }
        if (d.contains("心电") || d.contains("心内")) {
            return "心血管";
        }
        if (d.contains("眼科") || d.contains("耳鼻") || d.contains("口腔") || d.contains("五官")) {
            return "五官";
        }
        if (d.contains("妇科")) {
            return "妇科";
        }
        if (d.contains("中医")) {
            return "中医";
        }
        return d.isBlank() ? "其他" : d;
    }

    /** 生成编号 IT + yyyyMMdd + 4 位（当天已有条数 + 1）。 */
    private String nextTaskNo() {
        String day = LocalDate.now().format(DAY);
        String prefix = "IT" + day;
        Map<String, Object> row = one("SELECT COUNT(*) AS n FROM ai_interpret_task WHERE task_no LIKE ?", prefix + "%");
        int n = intOf(row.get("n"), 0) + 1;
        String no = prefix + String.format("%04d", n);
        // 极端并发下重试，最多 20 次
        for (int i = 0; i < 20; i++) {
            Integer c = jdbc.queryForObject("SELECT COUNT(*) FROM ai_interpret_task WHERE task_no = ?", Integer.class, no);
            if (c == null || c == 0) {
                return no;
            }
            n++;
            no = prefix + String.format("%04d", n);
        }
        return no;
    }

    /** 外部大模型润色（OpenAI 兼容 chat/completions），失败返回 null。 */
    private String tryLlm(String ruleSummary, Map<String, Object> person, List<Map<String, Object>> items) {
        try {
            StringBuilder ctx = new StringBuilder("受检者：").append(str(person.get("sexName"))).append("，")
                    .append(str(person.get("age"))).append("岁。报告要点：\n");
            for (Map<String, Object> it : items) {
                ctx.append("- ").append(str(it.get("title")));
                if (!str(it.get("value")).isBlank()) {
                    ctx.append("（").append(str(it.get("value"))).append("）");
                }
                ctx.append('\n');
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", str(llmModel));
            body.put("temperature", 0.2);
            body.put("messages", List.of(
                    Map.of("role", "system", "content",
                            "你是体检报告解读助手。只依据给定要点写 120 字以内的中文总述，"
                                    + "不诊断、不推断病因、不夸大风险，末尾提示以医生报告为准。"),
                    Map.of("role", "user", "content", ctx.toString())));
            String json = mapper.writeValueAsString(body);
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(str(llmUrl)))
                    .timeout(java.time.Duration.ofMillis(llmTimeoutMs))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + str(llmKey))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json, java.nio.charset.StandardCharsets.UTF_8))
                    .build();
            java.net.http.HttpResponse<String> resp = java.net.http.HttpClient.newHttpClient()
                    .send(req, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("大模型网关返回 {}，改用规则文案", resp.statusCode());
                return null;
            }
            com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(resp.body());
            com.fasterxml.jackson.databind.JsonNode content = root.path("choices").path(0).path("message").path("content");
            return content.isMissingNode() ? null : content.asText();
        } catch (Exception e) {
            log.warn("大模型润色失败，改用规则文案：{}", e.getMessage());
            return null;
        }
    }

    /* ===================== 台账 ===================== */

    /** 解读台账分页。 */
    public Map<String, Object> page(String keyword, Integer riskLevel, String dateFrom, String dateTo,
                                    int page, int size) {
        int p = Math.max(1, page);
        int s = Math.max(1, Math.min(size, 100));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            where.append(" AND (task_no LIKE ? OR pe_no LIKE ? OR name LIKE ? OR unit_name LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (riskLevel != null && riskLevel > 0) {
            where.append(" AND risk_level = ?");
            args.add(riskLevel);
        }
        if (dateFrom != null && !dateFrom.isBlank()) {
            where.append(" AND created_at >= ?");
            args.add(dateFrom + " 00:00:00");
        }
        if (dateTo != null && !dateTo.isBlank()) {
            where.append(" AND created_at <= ?");
            args.add(dateTo + " 23:59:59");
        }
        Map<String, Object> cnt = one("SELECT COUNT(*) AS n FROM ai_interpret_task" + where, args.toArray());
        int total = intOf(cnt.get("n"), 0);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((p - 1) * s);
        List<Map<String, Object>> rows = total == 0 ? List.of() : jdbc.queryForList(
                "SELECT task_id AS taskId, task_no AS taskNo, pe_no AS peNo, name, sex_name AS sexName, age,"
                        + " unit_name AS unitName, pkg_name AS pkgName, exam_date AS examDate,"
                        + " diag_cnt AS diagCnt, positive_cnt AS positiveCnt, critical_cnt AS criticalCnt,"
                        + " risk_level AS riskLevel, risk_label AS riskLabel, summary, source, operator,"
                        + " cost_ms AS costMs, created_at AS createdAt"
                        + " FROM ai_interpret_task" + where + " ORDER BY task_id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        out.put("rows", rows);
        return out;
    }

    /** 单条解读详情（含 sections / advice 解析）。 */
    public Map<String, Object> task(Object taskId) {
        Map<String, Object> row = one(
                "SELECT task_id AS taskId, task_no AS taskNo, pe_no AS peNo, name, sex_name AS sexName, age,"
                        + " unit_name AS unitName, pkg_name AS pkgName, exam_date AS examDate,"
                        + " diag_cnt AS diagCnt, positive_cnt AS positiveCnt, critical_cnt AS criticalCnt,"
                        + " risk_level AS riskLevel, risk_label AS riskLabel, summary, sections_json AS sectionsJson,"
                        + " advice_json AS adviceJson, caveat, source, model, cost_ms AS costMs, operator,"
                        + " created_at AS createdAt"
                        + " FROM ai_interpret_task WHERE task_id = ?", longOf(taskId));
        if (row.isEmpty()) {
            throw new IllegalArgumentException("解读记录不存在");
        }
        Object secJson = row.remove("sectionsJson");
        Object advJson = row.remove("adviceJson");
        try {
            row.put("sections", secJson == null ? List.of() : mapper.readValue(str(secJson), List.class));
        } catch (Exception e) {
            row.put("sections", List.of());
        }
        try {
            row.put("advice", advJson == null ? Map.of() : mapper.readValue(str(advJson), Map.class));
        } catch (Exception e) {
            row.put("advice", Map.of());
        }
        return row;
    }

    /** 删除一条解读记录。 */
    public boolean remove(Object taskId) {
        return jdbc.update("DELETE FROM ai_interpret_task WHERE task_id = ?", longOf(taskId)) > 0;
    }

    /** 解读看板。 */
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("taskTotal", intOf(one("SELECT COUNT(*) AS n FROM ai_interpret_task").get("n"), 0));
        kpi.put("taskToday", intOf(one("SELECT COUNT(*) AS n FROM ai_interpret_task WHERE created_at >= CURDATE()").get("n"), 0));
        kpi.put("personTotal", intOf(one("SELECT COUNT(DISTINCT pe_no) AS n FROM ai_interpret_task").get("n"), 0));
        kpi.put("highRisk", intOf(one("SELECT COUNT(*) AS n FROM ai_interpret_task WHERE risk_level = 3").get("n"), 0));
        kpi.put("midRisk", intOf(one("SELECT COUNT(*) AS n FROM ai_interpret_task WHERE risk_level = 2").get("n"), 0));
        kpi.put("ruleTotal", intOf(one("SELECT COUNT(*) AS n FROM ai_interpret_rule WHERE status_flag = 1").get("n"), 0));
        kpi.put("readablePerson", intOf(one("SELECT COUNT(DISTINCT visit_no) AS n FROM general_check_diagnosis WHERE report_flag = 1").get("n"), 0));
        kpi.put("avgCostMs", intOf(one("SELECT IFNULL(ROUND(AVG(cost_ms)),0) AS n FROM ai_interpret_task").get("n"), 0));
        out.put("kpi", kpi);
        try {
            out.put("trend", jdbc.queryForList(
                    "SELECT DATE_FORMAT(created_at,'%m-%d') AS d, COUNT(*) AS cnt,"
                            + " SUM(CASE WHEN risk_level=3 THEN 1 ELSE 0 END) AS high"
                            + " FROM ai_interpret_task WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 13 DAY)"
                            + " GROUP BY DATE_FORMAT(created_at,'%m-%d') ORDER BY d"));
        } catch (Exception e) {
            out.put("trend", List.of());
        }
        try {
            out.put("riskDist", jdbc.queryForList(
                    "SELECT risk_level AS riskLevel, COUNT(*) AS cnt FROM ai_interpret_task GROUP BY risk_level ORDER BY risk_level"));
        } catch (Exception e) {
            out.put("riskDist", List.of());
        }
        try {
            out.put("topDiag", jdbc.queryForList(
                    "SELECT diag_name AS diagName, COUNT(*) AS cnt FROM general_check_diagnosis"
                            + " WHERE report_flag = 1 GROUP BY diag_name ORDER BY cnt DESC LIMIT 10"));
        } catch (Exception e) {
            out.put("topDiag", List.of());
        }
        out.put("recent", jdbc.queryForList(
                "SELECT task_id AS taskId, task_no AS taskNo, name, pe_no AS peNo, risk_level AS riskLevel,"
                        + " risk_label AS riskLabel, summary, created_at AS createdAt"
                        + " FROM ai_interpret_task ORDER BY task_id DESC LIMIT 8"));
        out.put("llmConfigured", !str(llmUrl).isBlank());
        out.put("ruleVersion", RULE_VERSION);
        return out;
    }

    /* ===================== 小工具 ===================== */

    private Map<String, Object> one(String sql, Object... args) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
            return rows.isEmpty() ? new LinkedHashMap<>() : rows.get(0);
        } catch (Exception e) {
            log.warn("查询失败：{} / {}", e.getMessage(), sql);
            return new LinkedHashMap<>();
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static int intOf(Object o, int def) {
        if (o == null) {
            return def;
        }
        if (o instanceof Number nb) {
            return nb.intValue();
        }
        try {
            return (int) Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static long longOf(Object o) {
        if (o == null) {
            return 0L;
        }
        if (o instanceof Number nb) {
            return nb.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }
}
