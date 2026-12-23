package dev.liskov.extras.villagers;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.liskov.extras.villagers.Cell.Shape.*;
import static dev.liskov.extras.villagers.Sleep.Cause.*;

class SleepTest {
    private static int cell(Cell.Shape side, Cell.Shape floor, int wall, int limit) {
        return Cell.collect((x,y,z) -> {
            if (z != 0 || x < 0 || x >= wall) return SOLID;
            if (x == 1 && y == -1) return floor;
            if (x == 1 && y == 0) return side;
            return y < 0 ? SOLID : CLEAR;
        }, new Cell.Foot(0,0,0), limit).size();
    }

    @Test void floodFill() {
        assertEquals(1,cell(CLEAR,SOLID,1,2));
        assertEquals(2,cell(CLEAR,SOLID,2,2));
        assertEquals(0,cell(CLEAR,SOLID,3,2)); // open side, door or gate
        assertEquals(0,cell(PARTIAL,SOLID,2,2)); // slab, carpet or trapdoor
        assertEquals(0,cell(UNKNOWN,SOLID,2,2));
        assertEquals(2,cell(CLEAR,CLEAR,2,2));
        assertEquals(0,cell(CLEAR,CLEAR,2,1)); // drop
        assertEquals(0,cell(SOLID,SOLID,3,2)); // step up, then down
        assertEquals(2,cell(SOLID,SOLID,2,2));
    }

    @Test void protections() {
        Settings s = new Settings();
        s.enabled = s.sleeping = true;
        assertNull(Sleep.protection(s,true,false,false,false));
        assertNotNull(Sleep.protection(s,false,true,false,false));
        assertNotNull(Sleep.protection(s,false,false,true,false));
        assertNotNull(Sleep.protection(s,false,false,false,true));
        s.keepBedOwnersAwake = s.keepFoodCarriersAwake = s.sleepingFarmers = false;
        assertNull(Sleep.protection(s,false,true,true,false));
        assertNotNull(Sleep.protection(s,true,false,false,false));
    }

    @Test void hazardsAndWakeHistory() {
        var causes = new Sleep.Cause[]{WATER,FIRE,DAMAGE,VEHICLE,LEAD,MOVED,UNSAFE};
        for (int i=0;i<causes.length;i++)
            assertEquals(causes[i],Sleep.hazard(i==0,i==1,i==2,i==3,i==4,i==5,i!=6));
        Sleep.History history = new Sleep.History();
        for (var cause : Sleep.Cause.values()) history.record(10,cause);
        assertEquals(Sleep.Cause.values().length,history.counts(1209).size());
        assertTrue(history.counts(1210).isEmpty());
        assertEquals(15,Sleep.range("pillager"));
        assertEquals(8,Sleep.range("husk"));
        assertEquals(10,Sleep.range("zoglin"));
        assertEquals(12,Sleep.range("ravager"));
        assertEquals(0,Sleep.range("cow"));
    }

    @Test void continuousSafety() {
        Sleep state = new Sleep();
        assertFalse(state.ready(0,null));
        assertFalse(state.ready(99,"trading"));
        assertFalse(state.ready(100,null));
        assertFalse(state.ready(199,null));
        assertTrue(state.ready(200,null));
    }
}
