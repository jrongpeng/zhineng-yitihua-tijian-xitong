package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * LIS/PACS/设备 外部项目编码与体检项目的对照表。
 *
 * @author hms
 */
@Data
@TableName("pe_api_item_map")
public class ApiItemMap {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** 外部系统：LIS / PACS / DEVICE */
    private String systemCode;

    /** 外部项目编码（LIS 检验码、PACS 检查码、仪器通道号） */
    private String outCode;

    /** 外部项目名称 */
    private String outName;

    /** 体检项目编码 pe_exam_item.item_code */
    private String itemCode;

    /** 体检项目名称（冗余，便于列表展示） */
    private String itemName;

    /** 结果类型覆盖：1数值 2定性 3文本 4影像所见，空表示取项目默认 */
    private Integer resultType;

    /** 单位覆盖（外部单位与本系统不同时填） */
    private String unit;

    /** 参考范围覆盖 */
    private String refRange;

    /** 1启用 0停用 */
    private Integer enabled;

    /** 备注 */
    private String remark;

    /** createdAt */
    private LocalDateTime createdAt;

    /** updatedAt */
    private LocalDateTime updatedAt;
}
