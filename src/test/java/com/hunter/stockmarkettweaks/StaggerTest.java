package com.hunter.stockmarkettweaks;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaggerTest {

    @Test
    void rotationCoversTheWholeCycle() {
        int first = Stagger.next(5);
        boolean[] seen = new boolean[5];
        seen[first] = true;
        for (int i = 0; i < 4; i++) {
            int phase = Stagger.next(5);
            assertTrue(phase >= 0 && phase < 5);
            seen[phase] = true;
        }
        for (boolean value : seen) {
            assertTrue(value, "every phase in the cycle must be handed out once");
        }
    }

    @Test
    void degenerateModuliReturnZero() {
        assertEquals(0, Stagger.next(0));
        assertEquals(0, Stagger.next(1));
        assertEquals(0, Stagger.next(-3));
    }

    @Test
    void fractionsAreInRangeAndSpread() {
        double a = Stagger.nextFraction();
        double b = Stagger.nextFraction();
        assertTrue(a >= 0.0 && a < 1.0, "fraction was " + a);
        assertTrue(b >= 0.0 && b < 1.0, "fraction was " + b);
        assertTrue(Math.abs(a - b) > 0.1, "consecutive fractions should not cluster");
    }
}
