package com.hms.service.checksheet.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检查单打印渲染数据（服务端组装，供批量打印 / PDF 生成使用）。
 *
 * @author hms
 */
@Data
public class CheckSheetRenderVO {

    /** 模板主表 + 明细 + 打印参数 */
    private CheckSheetTemplateVO template;

    /** 受检人信息：personId/peNo/name/sex/age/workUnit/registerDate */
    private Map<String, Object> person = new LinkedHashMap<>();

    /** 打印参数（冗余顶层，便于渲染端直接读取） */
    private CheckSheetPrintConfigVO printConfig;

    /** 参与打印的行（printFlag=1，按 sort 升序） */
    private List<Map<String, Object>> rows = new ArrayList<>();

    /** 按纸张可用高度与另起页标记分页后的行集合 */
    private List<List<Map<String, Object>>> pages = new ArrayList<>();

    /** 总页数 */
    private Integer totalPages;
}
