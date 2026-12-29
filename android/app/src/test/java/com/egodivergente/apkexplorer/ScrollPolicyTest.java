package com.egodivergente.apkexplorer;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScrollPolicyTest {
    private static UiNode list(int l,int t,int r,int b){UiNode n=UiNode.text("",l,t,r,b);n.scrollable=true;return n;}

    @Test public void onlyContentThatScrollsDownIsDragged(){
        assertNull("nothing scrolls",ActionPolicy.scroller(Arrays.asList(UiNode.text("Hola",0,0,1080,2400)),1080,2400));
        UiNode carousel=list(0,300,1080,1500);carousel.sideways=true;
        assertNull("a carousel is not vertical content",ActionPolicy.scroller(Arrays.asList(carousel),1080,2400));
        assertNull("a small box is not the page",ActionPolicy.scroller(Arrays.asList(list(0,0,1080,400)),1080,2400));
        UiNode page=list(0,200,1080,2200);
        assertSame(page,ActionPolicy.scroller(Arrays.asList(carousel,list(0,300,1080,1000),page),1080,2400));
    }

    @Test public void theDragGoesUpInsideTheContentAndNeverStartsOnAField(){
        UiNode page=list(0,200,1080,2200),field=UiNode.text("",300,1700,800,2100);field.editable=true;
        int[] free=ActionPolicy.scrollDrag(Arrays.asList(page),page,1080,2400,0);
        assertNotNull(free);assertTrue(free[1]<2200&&free[2]>200&&free[1]-free[2]>500);
        int[] d=ActionPolicy.scrollDrag(Arrays.asList(page,field),page,1080,2400,0);
        assertNotNull(d);
        assertFalse("starts on the field",d[0]>=field.left&&d[0]<field.right&&d[1]>=field.top&&d[1]<field.bottom);
        int[] low=ActionPolicy.scrollDrag(Arrays.asList(page),page,1080,2400,500);
        assertTrue("away from the stop control",low[2]>500);
        field.left=0;field.right=1080;field.top=200;field.bottom=2200;
        assertNull("a page that is all a field stays as it is",ActionPolicy.scrollDrag(Arrays.asList(page,field),page,1080,2400,0));
    }

    @Test public void onlyOurOwnFloatingControlIsKeptClear(){
        String self="com.egodivergente.apkexplorer";
        List<ActionPolicy.Win> wins=Arrays.asList(new ActionPolicy.Win(self,ActionPolicy.Win.APPLICATION,1,false,0,0,1080,2400),new ActionPolicy.Win("com.android.systemui",ActionPolicy.Win.SYSTEM,9,false,0,0,1080,90));
        assertEquals(0,ActionPolicy.ownOverlayBottom(wins,self));
        List<ActionPolicy.Win> more=new ArrayList<>(wins);more.add(new ActionPolicy.Win(self,ActionPolicy.Win.SYSTEM,10,false,300,100,780,230));
        assertEquals(230,ActionPolicy.ownOverlayBottom(more,self));
    }
}
