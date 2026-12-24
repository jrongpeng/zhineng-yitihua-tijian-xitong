package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.security.annotation.RequiresPerm;
import com.hms.service.parse.ResultSaveService;
import com.hms.service.parse.dto.ResultSaveDTO;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 结果采集与重算接口。
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/result")
public class ResultController {

    private final ResultSaveService resultSaveService;

    /**
     * 构造控制器。
     */
    public ResultController(ResultSaveService resultSaveService) {
        this.resultSaveService = resultSaveService;
    }

    /**
     * 手工录入/补录结果。
     *
     * @param dto 结果
     * @return 结果ID
     */
    @PostMapping("/save")
    @RequiresPerm("exam:result:input")
    @Operation(summary = "结果录入", description = "统一走结果解析、单位换算、异常判定、阳性分级")
    public R<Long> save(@RequestBody ResultSaveDTO dto) {
        return R.ok(resultSaveService.saveResult(dto));
    }

    /**
     * 批量结果回传。
     *
     * @param dtos 结果列表
     * @return 成功条数
     */
    @PostMapping("/batch")
    @RequiresPerm("exam:result:input")
    @Operation(summary = "批量结果回传")
    public R<Integer> batch(@RequestBody List<ResultSaveDTO> dtos) {
        return R.ok(resultSaveService.saveBatch(dtos));
    }
}
