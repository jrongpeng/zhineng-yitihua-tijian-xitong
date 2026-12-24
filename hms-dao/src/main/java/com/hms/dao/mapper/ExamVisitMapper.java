package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ExamVisit;
import com.hms.dao.vo.PositiveStatVO;
import com.hms.dao.vo.VisitListVO;
import com.hms.dao.vo.VisitQuery;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * ExamVisit 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface ExamVisitMapper extends BaseMapper<ExamVisit> {

    /**
     * 分页查询体检列表（多表关联）。
     *
     * @param query 查询条件
     * @return 列表
     */
    List<VisitListVO> selectVisitPage(VisitQuery query);

    /**
     * 统计体检列表总数。
     *
     * @param query 查询条件
     * @return 总数
     */
    long countVisitPage(VisitQuery query);

    /**
     * 按日期统计阳性率。
     *
     * @param query 查询条件
     * @return 统计列表
     */
    List<PositiveStatVO> selectPositiveStat(VisitQuery query);
}
