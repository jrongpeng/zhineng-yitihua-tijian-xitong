package com.hms.common.core;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;

/**
 * 统一分页返回结构。默认每页 20 条，最大 200 条。
 *
 * @param <T> 列表元素类型
 * @author hms
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PageResult<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 200;
    public static final int MAX_EXPORT_SIZE = 10000;

    /** 数据列表 */
    private List<T> list;
    /** 总记录数 */
    private Long total;
    /** 当前页码 */
    private Integer pageNum;
    /** 每页条数 */
    private Integer pageSize;

    /**
     * 构造分页结果。
     *
     * @param list     数据列表
     * @param total    总数
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param <T>      元素类型
     * @return 分页结果
     */
    public static <T> PageResult<T> of(List<T> list, long total, int pageNum, int pageSize) {
        return new PageResult<>(list == null ? Collections.emptyList() : list, total, pageNum, pageSize);
    }

    /**
     * 规范化分页参数：页码小于1置1，每页条数小于1置默认，大于上限置上限。
     *
     * @param pageNum  原始页码
     * @param pageSize 原始每页条数
     * @return 长度为2的数组：[pageNum, pageSize]
     */
    public static int[] normalize(Integer pageNum, Integer pageSize) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? DEFAULT_PAGE_SIZE : pageSize;
        if (ps > MAX_PAGE_SIZE) {
            ps = MAX_PAGE_SIZE;
        }
        return new int[]{pn, ps};
    }
}
