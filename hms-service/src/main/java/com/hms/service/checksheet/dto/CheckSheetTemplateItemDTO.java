package com.hms.service.checksheet.dto;

import lombok.Data;

/**
 * 检查单模板明细入参。
 * refCode / refName / hospitalDepartmentName 由服务端按 refId 回填，不信任前端提交值。
 *
 * @author hms
 */
@Data
public class CheckSheetTemplateItemDTO {

    /** 明细ID（更新时可传，全量替换时忽略） */
    private String itemId;

    /** 类型：1组合项目/2体检项目/3分组标题/4固定文本 */
    private Integer itemType;

    /** 引用ID（组合项目 / 体检项目ID） */
    private String refId;

    /** 引用编码（服务端回填） */
    private String refCode;

    /** 引用名称（服务端回填） */
    private String refName;

    /** 所属科室ID（服务端回填） */
    private String hospitalDepartmentId;

    /** 所属科室名称（服务端回填） */
    private String hospitalDepartmentName;

    /** 分组标题（itemType=3 必填） */
    private String groupTitle;

    /** 打印显示名（可改写原名，≤100 字，清空回落 refName） */
    private String displayName;

    /** 显示顺序（服务端按提交顺序重排） */
    private Integer sort;

    /** 是否打印：1是/0否 */
    private Integer printFlag;

    /** 是否另起一页：1是/0否 */
    private Integer newPageFlag;
}
