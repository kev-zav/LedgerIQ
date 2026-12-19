package com.ledgeriq.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class GoalMathTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 19);

    @Test
    void monthlyNeededSpreadsRemainderOverWholeMonths() {
        // $10,000 emergency fund, $6,900 set aside, due Dec 2027: 12 months left -> $258.34/mo (rounded up).
        assertEquals(new BigDecimal("258.34"),
                GoalController.monthlyNeeded(bd("10000"), bd("6900"), LocalDate.of(2027, 12, 1), TODAY));
        assertEquals(BigDecimal.ZERO, GoalController.monthlyNeeded(bd("100"), bd("100"), LocalDate.of(2027, 1, 1), TODAY));
        assertEquals(BigDecimal.ZERO, GoalController.monthlyNeeded(bd("100"), bd("0"), null, TODAY));
        // Due this month: all of it now.
        assertEquals(new BigDecimal("50.00"), GoalController.monthlyNeeded(bd("50"), bd("0"), LocalDate.of(2026, 12, 31), TODAY));
    }

    @Test
    void percentIsCappedAndFloored() {
        assertEquals(69, GoalController.percent(bd("6900"), bd("10000")));
        assertEquals(100, GoalController.percent(bd("12000"), bd("10000")));
        assertEquals(0, GoalController.percent(bd("5"), bd("0")));
    }

    @Test
    void paceComparesAgainstStraightLine() {
        LocalDate start = LocalDate.of(2026, 1, 1);
        LocalDate end = LocalDate.of(2027, 1, 1);
        // ~96% of the year has passed: need ~$963 of $1,000.
        assertEquals(Boolean.TRUE, GoalController.onPace(bd("1000"), bd("970"), start, end, TODAY));
        assertEquals(Boolean.FALSE, GoalController.onPace(bd("1000"), bd("500"), start, end, TODAY));
        assertEquals(Boolean.TRUE, GoalController.onPace(bd("1000"), bd("1000"), start, end, LocalDate.of(2027, 6, 1)));
        assertNull(GoalController.onPace(bd("1000"), bd("0"), start, null, TODAY));
    }

    static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }
}
