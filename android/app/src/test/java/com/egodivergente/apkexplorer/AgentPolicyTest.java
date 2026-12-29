package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class AgentPolicyTest {
    @After public void spanish() { Txt.use("es"); }

    @Before public void english() { Txt.use("en"); }

    @Test public void defaultAllowsOnlyDebuggable() throws Exception {
        AgentPolicy p = AgentPolicy.parse(new String[0]);
        assertTrue(p.allows("com.me.app", true));
        assertFalse(p.allows("com.bank.app", false));
        assertFalse(p.help);
        assertEquals("debuggable apps", p.describe());
    }

    @Test public void allowListInEveryForm() throws Exception {
        AgentPolicy p = AgentPolicy.parse(new String[]{"--allow", "com.a.one,com.b.two", "--allow=com.c.three", "--allow", " com.d.four , "});
        for (String pkg : new String[]{"com.a.one", "com.b.two", "com.c.three", "com.d.four"}) assertTrue(pkg, p.allows(pkg, false));
        assertFalse(p.allows("com.e.five", false));
        assertEquals("debuggable apps + com.a.one, com.b.two, com.c.three, com.d.four", p.describe());
    }

    @Test public void allowAnyOpensEverything() throws Exception {
        AgentPolicy p = AgentPolicy.parse(new String[]{"--allow-any"});
        assertTrue(p.allows("com.bank.app", false));
        assertTrue(p.describe().contains("--allow-any"));
    }

    @Test public void languageAndHelp() throws Exception {
        assertEquals("es", AgentPolicy.parse(new String[]{"--lang", "es"}).language);
        assertEquals("en", AgentPolicy.parse(new String[]{"--lang=en"}).language);
        assertEquals("", AgentPolicy.parse(new String[0]).language);
        assertTrue(AgentPolicy.parse(new String[]{"-h"}).help);
        assertTrue(AgentPolicy.parse(new String[]{"--help"}).help);
    }

    @Test public void badOptionsAreRefused() throws Exception {
        String[][] bad = {{"--allow"}, {"--allow", "not a package"}, {"--allow=com.ok.app,../etc"}, {"--lang", "fr"}, {"--lang"}, {"--verbose"}, {"com.a.b"}};
        for (String[] args : bad) {
            try { AgentPolicy.parse(args); fail(String.join(" ", args)); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void refusalTellsTheAgentToAskThePerson() throws Exception {
        String r = AgentPolicy.parse(new String[0]).refusal("com.bank.app");
        assertTrue(r.contains("com.bank.app"));
        assertTrue(r.contains("--allow com.bank.app"));
        assertTrue(r.contains("ask them"));
    }

    @Test public void packageArgument() throws Exception {
        assertEquals("com.me.app", AgentPolicy.packageArg(new JSONObject().put("package", " com.me.app ")));
        for (Object bad : new Object[]{"", "app", "com.me.app; rm -rf /", "../com.x", 5}) {
            try { AgentPolicy.packageArg(new JSONObject().put("package", bad)); fail(String.valueOf(bad)); } catch (McpServer.ToolError expected) { }
        }
        try { AgentPolicy.packageArg(new JSONObject()); fail(); } catch (McpServer.ToolError expected) { }
    }

    @Test public void maxScreensLimits() throws Exception {
        assertEquals(AgentPolicy.DEFAULT_SCREENS, AgentPolicy.maxScreens(new JSONObject()));
        assertEquals(1, AgentPolicy.maxScreens(new JSONObject().put("max_screens", 1)));
        assertEquals(20, AgentPolicy.maxScreens(new JSONObject().put("max_screens", 20)));
        assertEquals(5, AgentPolicy.maxScreens(new JSONObject().put("max_screens", 5.0)));
        for (int any : new int[]{8, 15, 40, 125, 2500}) assertEquals("no ceiling of our own", any, AgentPolicy.maxScreens(new JSONObject().put("max_screens", any)));
        for (Object bad : new Object[]{0, -3, 2.5, "7", true, 3000000000L, 1e12, JSONObject.NULL}) {
            try { AgentPolicy.maxScreens(new JSONObject().put("max_screens", bad)); fail(String.valueOf(bad)); } catch (McpServer.ToolError expected) { }
        }
    }

    @Test public void waitIsClampedNeverRefused() throws Exception {
        assertEquals(0, AgentPolicy.waitSeconds(new JSONObject()));
        assertEquals(0, AgentPolicy.waitSeconds(new JSONObject().put("wait_seconds", -4)));
        assertEquals(30, AgentPolicy.waitSeconds(new JSONObject().put("wait_seconds", 30)));
        assertEquals(AgentPolicy.MAX_WAIT_SECONDS, AgentPolicy.waitSeconds(new JSONObject().put("wait_seconds", 600)));
        assertEquals(0, AgentPolicy.waitSeconds(new JSONObject().put("wait_seconds", "soon")));
    }

    @Test public void sessionArgumentOnlyTakesSessionIds() throws Exception {
        assertEquals("explore-1798300000000", AgentPolicy.sessionArg(new JSONObject().put("session_id", "explore-1798300000000"), "session_id"));
        assertEquals("replay-12", AgentPolicy.sessionArg(new JSONObject().put("s", " replay-12\n"), "s"));
        for (String bad : new String[]{"", "explore-", "explore-1/../../x", "../observe-1", "other-12", "explore-12a", "EXPLORE-12"}) {
            try { AgentPolicy.sessionArg(new JSONObject().put("s", bad), "s"); fail(bad); } catch (McpServer.ToolError expected) { assertTrue(expected.getMessage().contains("\"s\"")); }
        }
    }

    @Test public void positiveIntegers() throws Exception {
        assertEquals(7, AgentPolicy.positive(new JSONObject(), "page", 7, 9));
        assertEquals(3, AgentPolicy.positive(new JSONObject().put("page", 3), "page", 1, 9));
        for (Object bad : new Object[]{0, 10, 1.5, "2"}) {
            try { AgentPolicy.positive(new JSONObject().put("page", bad), "page", 1, 9); fail(String.valueOf(bad)); } catch (McpServer.ToolError expected) { }
        }
    }
}
