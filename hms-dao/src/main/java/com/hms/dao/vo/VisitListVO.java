package com.hms.dao.vo;

import com.hms.common.annotation.Sensitive;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 体检列表展示对象，姓名/手机号按数据权限脱敏。
 *
 * @author hms
 */
@Data
public class VisitListVO {

    private Long id;
    private String visitNo;

    /** 体检状态编码，见 VisitStatus */
    private Integer visitStatus;

    /** 最高阳性等级 A/B/C/D */
    private String positiveLevel;
    private Integer positiveCount;
    private LocalDateTime checkinTime;
    private LocalDateTime finishTime;
    private LocalDateTime createdAt;

    @Sensitive(Sensitive.Type.NAME)
    private String name;

    private Integer gender;
    private String archiveNo;

    @Sensitive(Sensitive.Type.PHONE)
    private String phoneHash;

    private String campusName;
    private String packageName;
    private Long companyId;
}
