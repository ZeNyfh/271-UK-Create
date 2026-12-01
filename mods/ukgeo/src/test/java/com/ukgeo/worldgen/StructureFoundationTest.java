package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StructureFoundationTest {
    @Test
    void fillsGapDownToSolid() {
        // index 0 = foundation, 1-3 air, 4 solid
        boolean[] col = {true, false, false, false, true};
        assertEquals(3, StructureFoundation.fillDepth(col, 0, StructureFoundation.MAX_DEPTH));
    }

    @Test
    void noFillWhenAlreadySupported() {
        boolean[] col = {true, true, false};
        assertEquals(0, StructureFoundation.fillDepth(col, 0, StructureFoundation.MAX_DEPTH));
    }

    @Test
    void respectsMaxDepthWithoutSolid() {
        boolean[] col = {true, false, false, false, false};
        assertEquals(0, StructureFoundation.fillDepth(col, 0, 3));
    }

    @Test
    void respectsMaxDepthWithSolidBeyond() {
        boolean[] col = {true, false, false, false, false, true};
        assertEquals(0, StructureFoundation.fillDepth(col, 0, 3));
        assertEquals(4, StructureFoundation.fillDepth(col, 0, 5));
    }
}
