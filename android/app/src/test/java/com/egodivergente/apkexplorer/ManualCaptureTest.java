package com.egodivergente.apkexplorer;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManualCaptureTest {
    private static final String[] DAYS={"Lunes 1","Martes 2","Miércoles 3"};
    private static ScreenSignature month(){
        List<UiNode> nodes=new ArrayList<>();nodes.add(UiNode.text("Diciembre",0,0,400,60));
        for(int i=0;i<DAYS.length;i++)nodes.add(UiNode.text(DAYS[i],0,100+i*80,400,160+i*80));
        return ScreenSignature.of(nodes,1);
    }
    private static ExplorationModel.Screen press(ExplorationModel m){
        ExplorationModel.Screen s=m.manual(month(),new long[4],new ArrayList<>(),"Diciembre",false,"Diciembre","");
        m.markCaptured(s,"screens/diciembre/"+s.id+".png","screens/diciembre/"+s.id+".xml");
        return s;
    }

    /** The case Vidal saw: the calendar in December, and again with its legend open over the same screen. */
    @Test public void everyPressIsACaptureOfItsOwnEvenWhenNothingChanged(){
        ExplorationModel m=new ExplorationModel();
        ExplorationModel.Screen month=press(m),legend=press(m),again=press(m);
        assertEquals(3,m.capturedCount());assertEquals(3,m.screens.size());
        assertEquals(3,new HashSet<>(Arrays.asList(month.id,legend.id,again.id)).size());
        assertEquals(3,new HashSet<>(Arrays.asList(month.image,legend.image,again.image)).size());
        assertEquals("the first one keeps its files","screens/diciembre/"+month.id+".png",m.screens.get(month.id).image);
        assertEquals(0,m.duplicateObservations);
        assertEquals("Diciembre",again.title);
    }

    @Test public void exploringAloneStillDiscardsRepeats(){
        ExplorationModel m=new ExplorationModel();
        assertTrue(m.observe(month(),new long[4],new ArrayList<>(),"Diciembre","").isNew);
        assertFalse(m.observe(month(),new long[4],new ArrayList<>(),"Diciembre","").isNew);
        assertEquals(1,m.screens.size());
    }
}
