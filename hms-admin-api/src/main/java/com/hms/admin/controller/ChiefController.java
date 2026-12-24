package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.dao.entity.ExamVisit;
import com.hms.dao.mapper.ExamVisitMapper;
import com.hms.security.annotation.RequiresPerm;
import com.hms.service.core.VisitStatusMachine;
import com.hms.service.kb.KnowledgeMatchService;
import com.hms.service.kb.MatchedConclusion;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 预总检与知识库推荐接口。
 *
 * @author hms
 */
@RestController
@RequestMapping("/admin/chief")
public class ChiefController {

    private final KnowledgeMatchService knowledgeMatchService;
    private final VisitStatusMachine statusMachine;
    private final ExamVisitMapper visitMapper;

    /**
     * 构造控制器。
     */
    public ChiefController(KnowledgeMatchService knowledgeMatchService,
                           VisitStatusMachine statusMachine, ExamVisitMapper visitMapper) {
        this.knowledgeMatchService = knowledgeMatchService;
        this.statusMachine = statusMachine;
        this.visitMapper = visitMapper;
    }

    /**
     * 预总检：获取知识库推荐结论。
     *
     * @param visitId 体检ID
     * @return 推荐结论
     */
    @GetMapping("/pre/{visitId}")
    @RequiresPerm("exam:chief:pre")
    @Operation(summary = "预总检推荐结论")
    public R<List<MatchedConclusion>> preChief(@PathVariable Long visitId) {
        ExamVisit visit = visitMapper.selectById(visitId);
        if (visit == null) {
            return R.fail("10002", "体检记录不存在");
        }
        return R.ok(knowledgeMatchService.match(visitId, 0L, 0L, visit.getCampusId()));
    }

    /**
     * 状态流转：由调用方传入目标状态，统一经状态机校验。
     *
     * @param visitId   体检ID
     * @param target    目标状态
     * @param reason    退回理由
     * @return 是否成功
     */
    @PostMapping("/status/{visitId}")
    @RequiresPerm("exam:chief:audit")
    @Operation(summary = "体检状态流转")
    public R<Boolean> changeStatus(@PathVariable Long visitId,
                                   @RequestParam int target,
                                   @RequestParam(required = false) String reason) {
        ExamVisit visit = visitMapper.selectById(visitId);
        if (visit == null) {
            return R.fail("10002", "体检记录不存在");
        }
        boolean needReason = visit.getVisitStatus() == 70 && target == 60;
        if (needReason && (reason == null || reason.trim().isEmpty())) {
            return R.fail("10000", "总审退回必须填写理由");
        }
        statusMachine.check(visit.getVisitStatus(), target, needReason, true, false);
        ExamVisit upd = new ExamVisit();
        upd.setId(visitId);
        upd.setVisitStatus(target);
        visitMapper.updateById(upd);
        return R.ok(true);
    }
}
