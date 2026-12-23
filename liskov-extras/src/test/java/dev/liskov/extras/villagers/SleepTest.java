package dev.liskov.extras.villagers;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.liskov.extras.villagers.Sleep.Cause.*;

class SleepTest {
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
