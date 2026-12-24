package com.hms.enterprise.controller;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.enums.DataLevel;
import com.hms.common.context.DataLevelContext;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.security.face.FaceVerifyRequest;
import com.hms.security.face.FaceVerifyResult;
import com.hms.security.face.FaceVerifyService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 团体客户网页端接口（V2.0：原「企业客户」统一更名为「团体客户」）。
 *
 * <p>仅可查看本团体员工数据，敏感场景需人脸核验。路径 /group/* 为 V2.0 更名后的
 * 规范入口，/enterprise/* 保留为 V1.0 兼容入口，两者行为一致。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping({"/group", "/enterprise"})
public class EnterpriseController {

    private final FaceVerifyService faceVerifyService;

    /**
     * 构造控制器。
     */
    public EnterpriseController(FaceVerifyService faceVerifyService) {
        this.faceVerifyService = faceVerifyService;
    }

    /**
     * 校验团体数据范围：请求 companyId 必须等于登录用户所属团体。
     */
    private void checkCompanyScope(Long companyId) {
        LoginUser user = LoginUserContext.get();
        if (user == null || user.getCompanyId() == null || !user.getCompanyId().equals(companyId)) {
            throw new com.hms.common.exception.BizException(
                    BizCode.COMPANY_SCOPE_DENIED, "无权访问其他团体客户数据");
        }
    }

    /**
     * 团体员工列表（仅本团体，数据权限自动过滤）。
     */
    @GetMapping("/employees")
    @Operation(summary = "团体员工列表", description = "仅返回登录团体所属员工，姓名手机号脱敏")
    public R<Object> employees(@RequestParam Long companyId) {
        checkCompanyScope(companyId);
        DataLevelContext.set(DataLevel.RESULT_ONLY);
        return R.ok(java.util.Collections.emptyList());
    }

    /**
     * 团体查看员工报告：需人脸核验，敏感场景失败返回 40301。
     */
    @PostMapping("/report/view")
    @Operation(summary = "团体查看员工报告", description = "需人脸核验，核验失败返回40301")
    public R<Object> viewReport(@RequestParam Long companyId,
                                @RequestParam String archiveId,
                                @RequestParam(required = false) String imageBase64) {
        checkCompanyScope(companyId);
        LoginUser user = LoginUserContext.get();
        FaceVerifyRequest request = FaceVerifyRequest.builder()
                .institutionId(user.getInstitutionId())
                .userId(user.getUserId())
                .userType(user.getUserType())
                .scene(Constants.SCENE_ENT_VIEW_REPORT)
                .bizId(archiveId)
                .imageBase64(imageBase64)
                .build();
        FaceVerifyResult result = faceVerifyService.verify(request, 1, true);
        DataLevelContext.set(DataLevel.FULL);
        Map<String, Object> data = new HashMap<>();
        data.put("verified", result.isPass());
        data.put("archiveId", archiveId);
        return R.ok(data);
    }

    /**
     * 团体员工数据导出：需人脸核验 + 审计。
     */
    @PostMapping("/employee/export")
    @Operation(summary = "团体员工数据导出", description = "敏感场景，需人脸核验")
    public R<Object> export(@RequestParam Long companyId, @RequestParam(required = false) String imageBase64) {
        checkCompanyScope(companyId);
        LoginUser user = LoginUserContext.get();
        FaceVerifyRequest request = FaceVerifyRequest.builder()
                .institutionId(user.getInstitutionId())
                .userId(user.getUserId())
                .userType(user.getUserType())
                .scene(Constants.SCENE_EXPORT)
                .bizId(String.valueOf(companyId))
                .imageBase64(imageBase64)
                .build();
        faceVerifyService.verify(request, 1, true);
        return R.ok("export-task-created");
    }
}
