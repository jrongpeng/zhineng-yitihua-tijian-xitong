package com.hms.service.core;

import com.hms.common.core.BizCode;
import com.hms.common.enums.VisitStatus;
import com.hms.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 体检状态机（单点校验）。所有状态流转必须经此类校验，非法流转抛 20001。
 * 规则：
 * 10→20→30→40→50→60→70→80→90
 * 40→30 允许（补检）；50→60 需全部检项已出结果（由调用方保证）；
 * 60→50 允许（总检退回）；70→60 允许（总审退回，需理由）；任意→99 需管理员且已出报告不可作废。
 *
 * @author hms
 */
@Component
public class VisitStatusMachine {

    /** 允许的流转白名单 */
    private static final Map<Integer, Set<Integer>> ALLOWED = new HashMap<>();

    static {
        ALLOWED.put(10, set(20, 99));
        ALLOWED.put(20, set(30, 99));
        ALLOWED.put(30, set(40, 99));
        ALLOWED.put(40, set(30, 50, 99));
        ALLOWED.put(50, set(60, 99));
        ALLOWED.put(60, set(50, 70, 99));
        ALLOWED.put(70, set(60, 80, 99));
        ALLOWED.put(80, set(90, 99));
        ALLOWED.put(90, Collections.emptySet());
        ALLOWED.put(99, Collections.emptySet());
    }

    private static Set<Integer> set(Integer... codes) {
        return new HashSet<>(Arrays.asList(codes));
    }

    /**
     * 校验状态流转是否合法，非法抛异常。
     *
     * @param from        原状态编码
     * @param to          目标状态编码
     * @param needReason  退回是否需要理由，由调用方传入（仅记录，理由内容由业务方校验）
     * @param isAdmin     是否管理员（作废需要）
     * @param hasReport   是否已出报告（已出报告不可作废）
     */
    public void check(int from, int to, boolean needReason, boolean isAdmin, boolean hasReport) {
        VisitStatus fromEnum = VisitStatus.of(from);
        VisitStatus toEnum = VisitStatus.of(to);
        if (toEnum == VisitStatus.VOID) {
            if (!isAdmin || hasReport) {
                throw new BizException(BizCode.VISIT_STATUS_ILLEGAL,
                        "非法的状态流转：已出报告不可作废或无权作废");
            }
            return;
        }
        Set<Integer> allowed = ALLOWED.getOrDefault(from, Collections.emptySet());
        if (!allowed.contains(to)) {
            throw new BizException(BizCode.VISIT_STATUS_ILLEGAL,
                    "非法的状态流转：" + fromEnum.getDesc() + "→" + toEnum.getDesc());
        }
        if (needReason && from == 70 && to == 60) {
            // 理由非空的校验由调用方在执行前完成，此处仅标记该流转需要理由
        }
    }

    /**
     * 简化校验（无需管理员上下文的场景）。
     *
     * @param from 原状态
     * @param to   目标状态
     */
    public void check(int from, int to) {
        check(from, to, false, true, false);
    }
}
