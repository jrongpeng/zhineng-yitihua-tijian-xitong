package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * ExamConclusionItem 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_conclusion_item")
public class ExamConclusionItem {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** conclusion_id */
    private Long conclusionId;

    /** visit_id */
    private Long visitId;

    /** item_code */
    private String itemCode;

    /** item_name */
    private String itemName;

    /** result_text */
    private String resultText;

    /** ref_range */
    private String refRange;

    /** abnormal_flag */
    private Integer abnormalFlag;

    /** 逐项结论 */
    private String conclusionItemText;

    /** 来源知识库 */
    private Long kbConclusionId;

    /** is_modified */
    private Integer isModified;
}
