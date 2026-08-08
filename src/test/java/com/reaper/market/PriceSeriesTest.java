package com.reaper.market;

import java.math.BigDecimal;

import com.reaper.TestSupport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证 PriceSeries 的 1-based tick 索引与原版 Groovy 负索引语义一致 */
class PriceSeriesTest {

    @Test
    void tickIndexingMatchesGroovyNegativeIndex() {
        // p[-1] = 最新, p[-2] = 倒数第二 ...
        PriceSeries ps = TestSupport.series(100, 101, 102, 103, 104);
        assertEquals(TestSupport.bd(104), ps.tick(1));
        assertEquals(TestSupport.bd(103), ps.tick(2));
        assertEquals(TestSupport.bd(100), ps.tick(5));
    }

    @Test
    void windowSlidesAndDropsOldest() {
        PriceSeries ps = new PriceSeries(3);
        ps.add(TestSupport.bd(1));
        ps.add(TestSupport.bd(2));
        ps.add(TestSupport.bd(3));
        ps.add(TestSupport.bd(4));
        assertEquals(3, ps.size());
        assertEquals(TestSupport.bd(4), ps.tick(1));
        assertThrows(IllegalArgumentException.class, () -> ps.tick(4));
    }

    @Test
    void maxMinRanges() {
        // 原版: p[-6..-2].max() = tick(6)..tick(2) 的最大值
        PriceSeries ps = TestSupport.series(100, 101, 99, 102, 98, 103, 97);
        assertEquals(TestSupport.bd(103), ps.max(6, 2));
        assertEquals(TestSupport.bd(98), ps.min(6, 2));
        // 原版: p[-6..-3].max() 排除 tick(2)
        assertEquals(TestSupport.bd(102), ps.max(6, 3));
        // 全窗口
        assertEquals(TestSupport.bd(103), ps.max(ps.size(), 1));
        assertEquals(TestSupport.bd(97), ps.min(ps.size(), 1));
    }

    @Test
    void isFull() {
        PriceSeries ps = new PriceSeries(2);
        assertFalse(ps.isFull());
        ps.add(TestSupport.bd(1));
        assertFalse(ps.isFull());
        ps.add(TestSupport.bd(2));
        assertTrue(ps.isFull());
        // 溢出后保持满
        ps.add(TestSupport.bd(3));
        assertTrue(ps.isFull());
        assertEquals(0, BigDecimal.valueOf(3).compareTo(ps.tick(1)));
    }
}
