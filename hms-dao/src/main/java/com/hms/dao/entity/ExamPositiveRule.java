package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 阳性判定规则实体（检验 + 影像）。
 * LAB：倍数 / 绝对切点 / 定性；IMG：按器官的结节尺寸与分级规则。
 *
 * @author hms
 */
@Data
@TableName("exam_positive_rule")
public class ExamPositiveRule {

    /** 主键 */
    @TableId(value = "rule_id", type = IdType.AUTO)
    private Long ruleId;

    /** 规则域：LAB 检验 / IMG 影像 */
    private String ruleScope;

    /** 项目编码（与 LIS/PACS 对齐，可空） */
    private String ruleCode;

    /** 规则名：检验项目名 / 器官名 */
    private String ruleName;

    /** 别名，英文逗号分隔 */
    private String aliases;

    /** 算法：ratio_high/ratio_low/abs_high/abs_low/abs_both/qual_plus/qual_positive/nodule */
    private String mode;

    /** 单位 */
    private String unit;

    /** 阈值配置 JSON，档位数组必须从重到轻 */
    private String tiersJson;

    /** 缺参考范围时的默认级别 */
    private String norefLevel;

    /** 定性阳性项目固定级别 */
    private String level;

    /** 匹配优先级，数字小者优先 */
    private Integer priority;

    /** 是否启用 */
    private Integer enabled;

    /** 阈值依据（实测样本） */
    private String evidence;

    /** 备注 */
    private String remark;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_at */
    private LocalDateTime updatedAt;

    /** 逻辑删除 */
    private Integer isDeleted;
}
