package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.OrgInstitution;
import org.apache.ibatis.annotations.Mapper;

/**
 * OrgInstitution 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface OrgInstitutionMapper extends BaseMapper<OrgInstitution> {
}
