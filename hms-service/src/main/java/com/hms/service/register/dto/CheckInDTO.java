package com.hms.service.register.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 到检登记请求。
 *
 * @author hms
 */
@Data
public class CheckInDTO {

    @NotNull(message = "机构ID不能为空")
    private Long institutionId;
    @NotNull(message = "院区ID不能为空")
    private Long campusId;
    @NotNull(message = "院区码不能为空")
    private Integer campusCode;
    @NotNull(message = "套餐不能为空")
    private Long packageId;
    @NotNull(message = "身份证哈希不能为空")
    private String idCardHash;
    @NotNull(message = "姓名不能为空")
    private String name;
    @NotNull(message = "性别不能为空")
    private Integer gender;
    private String phone;
    private Long appointmentId;
    private Long companyId;
    private Integer visitType;
    private Integer checkinType;
    private Long operatorId;
}
