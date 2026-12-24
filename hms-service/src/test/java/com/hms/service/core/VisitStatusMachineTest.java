package com.hms.service.core;

import com.hms.common.core.BizCode;
import com.hms.common.enums.VisitStatus;
import com.hms.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 体检状态机单元测试。
 *
 * @author hms
 */
class VisitStatusMachineTest {

    private VisitStatusMachine machine;

    @BeforeEach
    void setUp() {
        machine = new VisitStatusMachine();
    }

    @Test @DisplayName("正常流转链路 10→20→30→40→50→60→70→80→90")
    void normalFlow() {
        int[][] pairs = {{10,20},{20,30},{30,40},{40,50},{50,60},{60,70},{70,80},{80,90}};
        for (int[] pair : pairs) {
            final int from = pair[0];
            final int to = pair[1];
            assertDoesNotThrow(() -> machine.check(from, to));
        }
    }

    @Test @DisplayName("补检 40→30 允许")
    void recheck() {
        assertDoesNotThrow(() -> machine.check(40, 30));
    }

    @Test @DisplayName("总检退回 60→50 允许")
    void chiefReturn() {
        assertDoesNotThrow(() -> machine.check(60, 50));
    }

    @Test @DisplayName("总审退回 70→60 允许")
    void auditReturn() {
        assertDoesNotThrow(() -> machine.check(70, 60));
    }

    @Test @DisplayName("非法跳转 10→60 被拒")
    void illegalJump() {
        BizException e = assertThrows(BizException.class, () -> machine.check(10, 60));
        assertEquals(BizCode.VISIT_STATUS_ILLEGAL, e.getCode());
    }

    @Test @DisplayName("逆向跳转 80→30 被拒")
    void illegalReverse() {
        assertThrows(BizException.class, () -> machine.check(80, 30));
    }

    @Test @DisplayName("作废需管理员且未出报告")
    void voidCheck() {
        assertThrows(BizException.class, () -> machine.check(30, 99, false, false, false));
        assertThrows(BizException.class, () -> machine.check(30, 99, false, true, true));
        assertDoesNotThrow(() -> machine.check(30, 99, false, true, false));
    }

    @Test @DisplayName("已闭环不可再流转")
    void closedTerminal() {
        assertThrows(BizException.class, () -> machine.check(90, 80));
    }

    @Test @DisplayName("非法状态编码抛异常")
    void invalidCode() {
        assertThrows(BizException.class, () -> machine.check(999, 20));
    }

    @Test @DisplayName("状态枚举编码正确")
    void enumCodes() {
        assertEquals(10, VisitStatus.APPOINTED.getCode());
        assertEquals(40, VisitStatus.EXAM_FINISHED.getCode());
        assertEquals(80, VisitStatus.REPORT_PUBLISHED.getCode());
        assertEquals(90, VisitStatus.FOLLOWUP_CLOSED.getCode());
        assertEquals(99, VisitStatus.VOID.getCode());
    }
}
