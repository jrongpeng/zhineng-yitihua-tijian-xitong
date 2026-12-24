package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 影像结节命中明细实体：一条影像结果可命中多个结节句。
 *
 * @author hms
 */
@Data
@TableName("exam_positive_nodule")
public class ExamPositiveNodule {

    /** 主键 */
    @TableId(value = "finding_id", type = IdType.AUTO)
    private Long findingId;

    /** institution_id */
    private Long institutionId;

    /** campus_id */
    private Long campusId;

    /** visit_id */
    private Long visitId;

    /** exam_result.id */
    private Long resultId;

    /** 项目编码 */
    private String itemCode;

    /** 项目名称 */
    private String itemName;

    /** 器官 */
    private String organ;

    /** 具体部位 */
    private String site;

    /** 回声/密度 */
    private String echo;

    /** 尺寸原文 */
    private String sizeText;

    /** 最大径(mm) */
    private BigDecimal sizeMaxMm;

    /** 测量维度个数 */
    private Integer sizeCount;

    /** 分级体系 */
    private String gradeSystem;

    /** 分级值 */
    private String gradeValue;

    /** 判定级别 A/B/C/D，空=不报 */
    private String level;

    /** 命中的尺寸模式 */
    private String patternId;

    /** 是否否定句 */
    private Integer negated;

    /** 命中的原句 */
    private String sentence;

    /** 规则版本 */
    private String scanVersion;

    /** created_at */
    private LocalDateTime createdAt;
}
