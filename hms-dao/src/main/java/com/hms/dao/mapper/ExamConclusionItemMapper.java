package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ExamConclusionItem;
import org.apache.ibatis.annotations.Mapper;

/**
 * ExamConclusionItem 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface ExamConclusionItemMapper extends BaseMapper<ExamConclusionItem> {
}
