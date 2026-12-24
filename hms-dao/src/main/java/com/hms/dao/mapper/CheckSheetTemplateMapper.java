package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.CheckSheetTemplate;
import com.hms.dao.vo.TemplateItemCount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

/**
 * 检查单模板主表数据访问层。
 *
 * @author hms
 */
@Mapper
public interface CheckSheetTemplateMapper extends BaseMapper<CheckSheetTemplate> {

    /**
     * 默认模板互斥：同院区 + 同体检类别的其他启用模板取消默认。
     *
     * @param id                  当前模板ID
     * @param hospitalId          院区ID（空串表示全院通用）
     * @param examinationCategory 体检类别
     * @return 受影响行数
     */
    @Update("UPDATE pe_check_sheet_template SET default_flag = 0, default_flag_name = '否' "
            + "WHERE check_sheet_template_id <> #{id} AND active_flag = 1 "
            + "AND IFNULL(hospital_id, '') = IFNULL(#{hospitalId}, '') "
            + "AND IFNULL(examination_category, -1) = IFNULL(#{examinationCategory}, -1)")
    int clearDefaultOthers(@Param("id") Long id,
                           @Param("hospitalId") String hospitalId,
                           @Param("examinationCategory") Integer examinationCategory);

    /**
     * 批量统计模板明细数（GROUP BY，一次查询）。
     *
     * @param ids 模板ID集合
     * @return 每个模板的明细数
     */
    @Select("<script>"
            + "SELECT check_sheet_template_id AS templateId, COUNT(1) AS itemCount "
            + "FROM pe_check_sheet_template_item "
            + "WHERE check_sheet_template_id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "GROUP BY check_sheet_template_id"
            + "</script>")
    List<TemplateItemCount> countItemsByTemplateIds(@Param("ids") Collection<Long> ids);
}
