package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ExamPackage 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_package")
public class ExamPackage {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** package_code */
    private String packageCode;

    /** package_name */
    private String packageName;

    /** gender_limit */
    private Integer genderLimit;

    /** price */
    private BigDecimal price;

    /** original_price */
    private BigDecimal originalPrice;

    /** 1分院独享 2全院共享 */
    private Integer scopeType;

    /** 分院独享时的院区ID列表 */
    private String campusIds;

    /** suitable_crowd */
    private String suitableCrowd;

    /** description */
    private String description;

    /** 0下架 1上架 */
    private Integer status;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_by */
    private Long updatedBy;

    /** updated_at */
    private LocalDateTime updatedAt;

    /** is_deleted */
    @TableLogic
    private Integer isDeleted;
}
