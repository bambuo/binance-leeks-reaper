package com.reaper.market;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 交易对规格：stepSize 对齐与 tickSize 价格对齐 */
class SymbolSpecTest {

    private static final SymbolSpec SPEC = new SymbolSpec(
            new BigDecimal("0.0001"),   // minQty (SNDKB LOT_SIZE)
            new BigDecimal("0.0001"),   // stepSize
            new BigDecimal("0.01"));    // tickSize

    @Test
    void ceilToStepRoundsUp() {
        assertEquals(0, new BigDecimal("0.0002").compareTo(SPEC.ceilToStep(new BigDecimal("0.00015"))));
        assertEquals(0, new BigDecimal("0.0001").compareTo(SPEC.ceilToStep(new BigDecimal("0.0001"))));
        assertEquals(0, new BigDecimal("0.0002").compareTo(SPEC.ceilToStep(new BigDecimal("0.00011"))));
    }

    @Test
    void floorToStepRoundsDown() {
        assertEquals(0, new BigDecimal("0.0001").compareTo(SPEC.floorToStep(new BigDecimal("0.00015"))));
        assertEquals(0, new BigDecimal("0.0000").compareTo(SPEC.floorToStep(new BigDecimal("0.00009"))));
    }

    @Test
    void alignPriceToTickSize() {
        assertEquals(0, new BigDecimal("1213.35").compareTo(SPEC.alignPrice(new BigDecimal("1213.3521"))));
        assertEquals(0, new BigDecimal("1213.36").compareTo(SPEC.alignPrice(new BigDecimal("1213.3551"))));
    }
}
