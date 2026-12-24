package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.CustArchive;
import org.apache.ibatis.annotations.Mapper;

/**
 * CustArchive 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface CustArchiveMapper extends BaseMapper<CustArchive> {
}
