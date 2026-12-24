package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * ExamPackageItem 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_package_item")
public class ExamPackageItem {

    /** id */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** package_id */
    private Long packageId;

    /** item_id */
    private Long itemId;

    /** sort_no */
    private Integer sortNo;
}
