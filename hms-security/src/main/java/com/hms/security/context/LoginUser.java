package com.hms.security.context;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * 当前登录用户上下文对象。
 *
 * @author hms
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoginUser implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 用户ID */
    private Long userId;
    /** 机构ID */
    private Long institutionId;
    /** 院区ID，null 表示全院 */
    private Long campusId;
    /** 企业ID，企业端用户必填 */
    private Long companyId;
    /** 用户类型：1院内 2企业 3客户 */
    private Integer userType;
    /** 登录名 */
    private String username;
    /** 微信openid */
    private String openid;
    /** 持有权限标识集合 */
    private List<String> permissions;
    /** JWT 唯一标识 jti */
    private String jti;
    /** 数据权限级别 1完整 2仅结果 3不可查看 */
    private Integer dataLevel;
}
