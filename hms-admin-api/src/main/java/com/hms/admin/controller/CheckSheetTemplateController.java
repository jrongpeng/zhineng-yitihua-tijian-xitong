package com.hms.admin.controller;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.exception.BizException;
import com.hms.security.annotation.RequiresPerm;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.checksheet.CheckSheetTemplateService;
import com.hms.service.checksheet.dto.CheckSheetActiveDTO;
import com.hms.service.checksheet.dto.CheckSheetCopyDTO;
import com.hms.service.checksheet.dto.CheckSheetDefaultDTO;
import com.hms.service.checksheet.dto.CheckSheetTemplateSaveDTO;
import com.hms.service.checksheet.vo.CheckSheetRenderVO;
import com.hms.service.checksheet.vo.CheckSheetTemplateVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检查单设置接口（模板主表 + 明细 + 打印参数）。
 *
 * <p>接口路径按《检查单设置 · 前后端生成提示词》2.7 / 3.2 约定：
 * /api/medicare/checkSheetTemplate/*；权限点 checkSheet:list/add/edit/delete/preview。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/api/medicare/checkSheetTemplate")
@Tag(name = "检查单设置", description = "检查单打印模板与版式配置：分页/详情/保存/删除/复制/设默认/启停/渲染")
public class CheckSheetTemplateController {

    private final CheckSheetTemplateService service;

    public CheckSheetTemplateController(CheckSheetTemplateService service) {
        this.service = service;
    }

    @Operation(summary = "模板分页查询")
    @GetMapping("/page")
    @RequiresPerm("checkSheet:list")
    public R<Map<String, Object>> page(@RequestParam(required = false, defaultValue = "1") int current,
                                       @RequestParam(required = false, defaultValue = "20") int size,
                                       @RequestParam(required = false) String templateName,
                                       @RequestParam(required = false) String templateCode,
                                       @RequestParam(required = false) String hospitalId,
                                       @RequestParam(required = false) Integer examinationCategory,
                                       @RequestParam(required = false) Integer activeFlag,
                                       @RequestParam(required = false) Integer defaultFlag) {
        return R.ok(service.page(current, size, templateName, templateCode, hospitalId,
                examinationCategory, activeFlag, defaultFlag));
    }

    @Operation(summary = "按人员条件命中默认模板")
    @GetMapping("/default")
    @RequiresPerm("checkSheet:list")
    public R<CheckSheetTemplateVO> defaultTemplate(@RequestParam(required = false) String hospitalId,
                                                   @RequestParam(required = false) Integer examinationCategory,
                                                   @RequestParam(required = false) Integer sexLimit,
                                                   @RequestParam(required = false) Integer maritalStatus) {
        return R.ok(service.defaultTemplate(hospitalId, examinationCategory, sexLimit, maritalStatus));
    }

    @Operation(summary = "模板详情（主表 + 明细 + 打印参数）")
    @GetMapping("/{id}")
    @RequiresPerm("checkSheet:list")
    public R<CheckSheetTemplateVO> detail(@PathVariable String id) {
        return R.ok(service.detail(id));
    }

    @Operation(summary = "保存模板（新建 / 更新同一入口，一次事务提交三层结构）")
    @PostMapping("/save")
    public R<Map<String, Object>> save(@RequestBody CheckSheetTemplateSaveDTO dto) {
        // 新建需 checkSheet:add，编辑需 checkSheet:edit（无权限返回 403）
        boolean create = dto == null || dto.getCheckSheetTemplateId() == null
                || dto.getCheckSheetTemplateId().trim().isEmpty();
        requirePerm(create ? "checkSheet:add" : "checkSheet:edit");
        String id = service.save(dto);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkSheetTemplateId", id);
        return R.ok(out);
    }

    @Operation(summary = "删除模板（被登记单引用返回 409）")
    @DeleteMapping("/{id}")
    @RequiresPerm("checkSheet:delete")
    public R<Boolean> delete(@PathVariable String id) {
        service.delete(id);
        return R.ok(true);
    }

    @Operation(summary = "复制模板")
    @PostMapping("/copy")
    @RequiresPerm("checkSheet:add")
    public R<Map<String, Object>> copy(@RequestBody CheckSheetCopyDTO dto) {
        String id = service.copy(dto);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkSheetTemplateId", id);
        return R.ok(out);
    }

    @Operation(summary = "设为默认 / 取消默认")
    @PutMapping("/default")
    @RequiresPerm("checkSheet:edit")
    public R<Boolean> setDefault(@RequestBody CheckSheetDefaultDTO dto) {
        service.setDefault(dto);
        return R.ok(true);
    }

    @Operation(summary = "启用 / 停用")
    @PutMapping("/active")
    @RequiresPerm("checkSheet:edit")
    public R<Boolean> setActive(@RequestBody CheckSheetActiveDTO dto) {
        service.setActive(dto);
        return R.ok(true);
    }

    @Operation(summary = "明细预览数据（组装后的打印数据）")
    @GetMapping("/{id}/render")
    @RequiresPerm("checkSheet:preview")
    public R<CheckSheetRenderVO> render(@PathVariable String id,
                                        @RequestParam(required = false) String personId) {
        return R.ok(service.render(id, personId));
    }

    /** 手动校验权限点（保存接口按新建/编辑区分权限）。 */
    private static void requirePerm(String perm) {
        LoginUser user = LoginUserContext.get();
        if (user == null) {
            throw new BizException(BizCode.NO_LOGIN, "请先登录");
        }
        List<String> permissions = user.getPermissions();
        if (permissions == null || !permissions.contains(perm)) {
            throw new BizException(BizCode.NO_PERMISSION, "无操作权限：" + perm);
        }
    }
}
