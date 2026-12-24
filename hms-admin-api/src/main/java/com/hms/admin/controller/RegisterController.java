package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.common.core.PageResult;
import com.hms.dao.mapper.ExamVisitMapper;
import com.hms.dao.vo.VisitListVO;
import com.hms.dao.vo.VisitQuery;
import com.hms.security.annotation.RequiresPerm;
import com.hms.service.register.RegisterService;
import com.hms.service.register.dto.CheckInDTO;
import com.hms.service.register.vo.CheckInVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 现场登记兼容接口与体检列表接口。
 *
 * <p>「到检登记」与「现场登记」已合并为唯一的「现场登记」（前端 /onsite-register，
 * 数据落 visit_register）。此处的 /checkin 作为旧链路兼容保留，供导检单/条码
 * 生成等既有调用继续使用，新登记请走 /admin/v2/visit/save。</p>
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/register")
public class RegisterController {

    private final RegisterService registerService;
    private final ExamVisitMapper visitMapper;

    /**
     * 构造控制器。
     */
    public RegisterController(RegisterService registerService, ExamVisitMapper visitMapper) {
        this.registerService = registerService;
        this.visitMapper = visitMapper;
    }

    /**
     * 现场登记（兼容旧「到检登记」链路）。
     *
     * @param dto 登记请求
     * @return 导检单
     */
    @PostMapping("/checkin")
    @RequiresPerm("exam:register:add")
    @Operation(summary = "现场登记（兼容到检登记）", description = "生成体检号、展开套餐项目、生成条码")
    public R<CheckInVO> checkIn(@Valid @RequestBody CheckInDTO dto) {
        return R.ok(registerService.checkIn(dto));
    }

    /**
     * 分页查询体检列表。
     *
     * @param query 查询条件
     * @return 分页结果
     */
    @GetMapping("/list")
    @RequiresPerm("exam:register:list")
    @Operation(summary = "体检列表", description = "按数据权限返回脱敏后的体检列表")
    public R<PageResult<VisitListVO>> list(@Parameter VisitQuery query) {
        int[] np = PageResult.normalize(query.getPageNum(), query.getPageSize());
        query.setOffset((np[0] - 1) * np[1]);
        query.setPageSize(np[1]);
        List<VisitListVO> list = visitMapper.selectVisitPage(query);
        long total = visitMapper.countVisitPage(query);
        return R.ok(PageResult.of(list, total, np[0], np[1]));
    }
}
