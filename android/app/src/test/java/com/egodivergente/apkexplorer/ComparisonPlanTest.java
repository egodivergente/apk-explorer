package com.egodivergente.apkexplorer;

import java.util.*;
import org.json.*;
import org.junit.*;
import static org.junit.Assert.*;

public class ComparisonPlanTest {
    private static JSONArray steps(String... labels)throws JSONException{JSONArray a=new JSONArray();for(String l:labels)a.put(l.equals("back")?new JSONObject().put("kind","back"):ArchiveFixtures.click(l));return a;}

    @Test public void pairsOnlyStatesReachedByTheSameRoutePrefix()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",steps("Ajustes","back","Perfil"),0,1,3);
        JSONObject after=ArchiveFixtures.agent("com.example.app","replay_complete",steps("Ajustes","back","Cuenta"),0,1,3);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertTrue(p.errors.isEmpty());assertFalse(p.manual);
        assertEquals(2,p.pairs.size());
        assertEquals(0,p.pairs.get(0).step);assertEquals(1,p.pairs.get(1).step);
        assertEquals(Collections.singletonList(2),p.unpairedBefore);
        assertEquals(Collections.singletonList(2),p.unpairedAfter);
    }

    @Test public void ambiguousStepsAreNotPaired()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0,0);
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertTrue(p.pairs.isEmpty());
        assertEquals(2,p.unpairedBefore.size());assertEquals(1,p.unpairedAfter.size());
    }

    @Test public void differentPackagesProduceAnErrorAndNoPairs()throws Exception{
        ComparisonView.Plan p=ComparisonView.plan(ArchiveFixtures.agent("com.example.a","finished_partial",steps("A"),0),ArchiveFixtures.agent("com.example.b","finished_partial",steps("A"),0));
        assertFalse(p.errors.isEmpty());assertTrue(p.pairs.isEmpty());
    }

    @Test public void environmentDifferencesAreWarnings()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        after.getJSONObject("environment").put("font_scale","1.3");after.put("app_version","2.0");
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertEquals(1,p.pairs.size());
        assertTrue(p.warnings.toString(),p.warnings.stream().anyMatch(w->w.contains("tamaño de letra")));
        assertTrue(p.warnings.toString(),p.warnings.stream().anyMatch(w->w.startsWith("Versión distinta")));
    }

    @Test public void sameVersionIsFlaggedNotAsDifferent()throws Exception{
        ComparisonView.Plan p=ComparisonView.plan(ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0),ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0));
        assertTrue(p.warnings.stream().noneMatch(w->w.startsWith("Versión distinta")));
        assertTrue(p.warnings.stream().anyMatch(w->w.startsWith("Misma versión")));
    }

    @Test public void differentScreenGeometryFallsBackToManual()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        after.getJSONObject("environment").put("density_dpi",480);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertTrue(p.manual);assertTrue(p.pairs.isEmpty());
        assertTrue(p.warnings.stream().anyMatch(w->w.contains("densidad")));
    }

    @Test public void anotherDrawingDensityIsAWarningAndStillPairs()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        after.getJSONObject("environment").put("render_density_dpi",560);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertFalse(p.manual);assertEquals(1,p.pairs.size());
        assertTrue(p.warnings.toString(),p.warnings.stream().anyMatch(w->w.endsWith("densidad de dibujo: 320 → 560")));
        after.getJSONObject("environment").put("render_density_dpi",320);
        assertTrue(ComparisonView.plan(before,after).warnings.stream().noneMatch(w->w.contains("densidad")));
    }

    @Test public void observeCapturesRequireManualPairing()throws Exception{
        JSONObject before=ArchiveFixtures.agent("com.example.app","observed",new JSONArray(),0,0).put("mode","observe");
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertTrue(p.manual);assertTrue(p.pairs.isEmpty());assertFalse(p.reason.isEmpty());
    }

    @Test public void prefixLongerThanRouteNeverMatches()throws Exception{
        assertFalse(ComparisonView.samePrefix(steps("A"),steps("A"),2));
        assertTrue(ComparisonView.samePrefix(steps("A","B"),steps("A","C"),1));
    }

    @Test public void truncatedRoutesPairOnlyTheVerifiablePrefix()throws Exception{
        JSONArray kept=new JSONArray();for(int i=0;i<ArchiveValidator.LEGACY_ROUTE_STEPS;i++)kept.put(new JSONObject().put("kind","back"));
        JSONObject before=ArchiveFixtures.agent("com.example.app","finished_partial",kept,0,160,200).put("route_truncated",true).put("route_total_steps",230);
        before.getJSONObject("route").put("truncated",true).put("total_steps",230);
        JSONObject after=ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray(kept.toString()),0,160,200).put("route_truncated",true).put("route_total_steps",240);
        after.getJSONObject("route").put("truncated",true).put("total_steps",240);
        ComparisonView.Plan p=ComparisonView.plan(before,after);
        assertFalse(p.manual);
        assertEquals(2,p.pairs.size());
        assertEquals(0,p.pairs.get(0).step);assertEquals(160,p.pairs.get(1).step);
        assertEquals(Collections.singletonList(2),p.unpairedBefore);
        assertEquals(Collections.singletonList(2),p.unpairedAfter);
        assertTrue(p.warnings.toString(),p.warnings.stream().anyMatch(w->w.startsWith("Antes: recorrido truncado a 160 de 230")));
        assertTrue(p.warnings.toString(),p.warnings.stream().anyMatch(w->w.startsWith("Después: recorrido truncado a 160 de 240")));
    }

    @Test public void untruncatedRoutesHaveNoTruncationWarning()throws Exception{
        ComparisonView.Plan p=ComparisonView.plan(ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0),ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0));
        assertTrue(p.warnings.stream().noneMatch(w->w.contains("truncado")));
    }

    @Test public void runsThatNeverPressedAnythingStillShareTheirFirstScreen()throws Exception{
        ComparisonView.Plan p=ComparisonView.plan(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray(),0),ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray(),0));
        assertFalse(p.manual);
        assertEquals(1,p.pairs.size());
    }

    @Test public void gallerySectionsFollowCaptureOrder()throws Exception{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0,1);
        agent.getJSONArray("states").getJSONObject(1).put("section","ajustes");
        LinkedHashMap<String,List<GalleryView.Shot>> s=GalleryView.sections(agent);
        assertEquals(Arrays.asList("inicio","ajustes"),new ArrayList<>(s.keySet()));
        assertEquals(1,s.get("ajustes").get(0).index);
    }

    @Test public void galleryRowsStartEachSectionOnItsOwnLine()throws Exception{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0,1,2,3,4);
        agent.getJSONArray("states").getJSONObject(4).put("section","ajustes");
        List<Object> rows=GalleryView.rows(GalleryView.sections(agent),3);
        assertEquals("inicio · 4",rows.get(0));
        assertEquals(3,((List<?>)rows.get(1)).size());
        assertEquals(1,((List<?>)rows.get(2)).size());
        assertEquals("ajustes · 1",rows.get(3));
        assertEquals(4,((GalleryView.Shot)((List<?>)rows.get(4)).get(0)).index);
        assertEquals(5,rows.size());
    }

    @Test public void turningThePhoneKeepsTheSameCaptureInSight()throws Exception{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",steps("A"),0,1,2,3,4,5,6,7);
        for(int i=5;i<8;i++)agent.getJSONArray("states").getJSONObject(i).put("section","ajustes");
        LinkedHashMap<String,List<GalleryView.Shot>> sections=GalleryView.sections(agent);
        List<Object> tall=GalleryView.rows(sections,3),wide=GalleryView.rows(sections,6);
        GalleryView.Shot second=GalleryView.firstShot(tall,2);
        assertEquals(3,second.index);
        assertEquals(1,GalleryView.rowOf(wide,second));
        assertEquals(5,GalleryView.firstShot(tall,3).index);
        assertEquals(2,GalleryView.rowOf(wide,GalleryView.firstShot(tall,3)));
        assertEquals(0,GalleryView.rowOf(wide,null));
    }
}
