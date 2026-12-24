package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.OrgCampus;
import org.apache.ibatis.annotations.Mapper;

/**
 * OrgCampus 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface OrgCampusMapper extends BaseMapper<OrgCampus> {
}
