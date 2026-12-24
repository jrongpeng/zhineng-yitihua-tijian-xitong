package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * CustArchive 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("cust_archive")
public class CustArchive {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** institution_id */
    private Long institutionId;

    /** 档案号，全院唯一，仅总院生成 */
    private String archiveNo;

    /** name */
    private String name;

    /** 1男 2女 0未知 */
    private Integer gender;

    /** birthday */
    private LocalDate birthday;

    /** 加密存储，另存哈希用于匹配 */
    private String idCardNo;

    /** SHA-256，用于跨院区匹配 */
    private String idCardHash;

    /** 加密存储 */
    private String phone;

    /** phone_hash */
    private String phoneHash;

    /** marital_status */
    private Integer maritalStatus;

    /** occupation */
    private String occupation;

    /** 所属企业 */
    private Long companyId;

    /** 小程序openid */
    private String wxOpenid;

    /** wx_unionid */
    private String wxUnionid;

    /** 0正常 1已合并 2重复待处理 */
    private Integer mergeStatus;

    /** 合并目标档案 */
    private Long mergedToId;

    /** 首次体检时间 */
    private LocalDateTime firstVisitAt;

    /** created_by */
    private Long createdBy;

    /** created_at */
    private LocalDateTime createdAt;

    /** updated_by */
    private Long updatedBy;

    /** updated_at */
    private LocalDateTime updatedAt;

    /** is_deleted */
    @TableLogic
    private Integer isDeleted;
}
