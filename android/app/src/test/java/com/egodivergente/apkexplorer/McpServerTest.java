package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class McpServerTest {
    private StringWriter out;
    private McpServer server;

    @After public void spanish() { Txt.use("es"); }

    @Before public void setUp() {
        Txt.use("en");
        out = new StringWriter();
        McpServer.Tools tools = new McpServer.Tools() {
            @Override public JSONArray list() throws org.json.JSONException { return new JSONArray().put(new JSONObject().put("name", "echo")); }
            @Override public McpServer.Result call(String name, JSONObject args) throws Exception {
                switch (name) {
                    case "echo": return McpServer.Result.text(args.optString("say"));
                    case "refuse": throw new McpServer.ToolError("not allowed");
                    case "crash": throw new IllegalStateException("boom");
                    case "picture": return new McpServer.Result().addImage("AAAA", "image/png").addText("{}");
                    default: throw new McpServer.UnknownTool(name);
                }
            }
        };
        server = new McpServer(tools, out, Runnable::run, "9.9.9", "Read the rules.");
    }

    private List<JSONObject> replies() throws Exception {
        List<JSONObject> r = new ArrayList<>();
        for (String line : out.toString().split("\n")) if (!line.isEmpty()) r.add(new JSONObject(line));
        return r;
    }

    private JSONObject only(String line) throws Exception {
        server.handleLine(line);
        List<JSONObject> r = replies();
        assertEquals(out.toString(), 1, r.size());
        return r.get(0);
    }

    @Test public void initializeEchoesSupportedVersionAndDescribesServer() throws Exception {
        JSONObject r = only("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}");
        assertEquals("2.0", r.getString("jsonrpc"));
        assertEquals(1, r.getInt("id"));
        JSONObject res = r.getJSONObject("result");
        assertEquals("2025-06-18", res.getString("protocolVersion"));
        assertEquals("apk-explorer", res.getJSONObject("serverInfo").getString("name"));
        assertEquals("9.9.9", res.getJSONObject("serverInfo").getString("version"));
        assertTrue(res.getJSONObject("capabilities").has("tools"));
        assertEquals("Read the rules.", res.getString("instructions"));
    }

    @Test public void initializeOffersLatestVersionWhenAskedForUnknownOne() throws Exception {
        JSONObject r = only("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"1999-01-01\"}}");
        assertEquals("a", r.getString("id"));
        assertEquals(McpServer.VERSIONS.get(0), r.getJSONObject("result").getString("protocolVersion"));
    }

    @Test public void pingAndToolsList() throws Exception {
        server.handleLine("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
        server.handleLine("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\",\"params\":{}}");
        List<JSONObject> r = replies();
        assertEquals(2, r.size());
        assertEquals(0, r.get(0).getJSONObject("result").length());
        assertEquals("echo", r.get(1).getJSONObject("result").getJSONArray("tools").getJSONObject(0).getString("name"));
    }

    @Test public void notificationsGetNoReply() throws Exception {
        server.handleLine("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        server.handleLine("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":4}}");
        assertEquals("", out.toString());
    }

    @Test public void responsesFromClientAreIgnored() throws Exception {
        server.handleLine("{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{}}");
        assertEquals("", out.toString());
    }

    @Test public void unknownMethodIsMethodNotFound() throws Exception {
        JSONObject r = only("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"resources/list\"}");
        assertEquals(-32601, r.getJSONObject("error").getInt("code"));
        assertEquals(5, r.getInt("id"));
    }

    @Test public void garbageIsParseErrorWithNullId() throws Exception {
        JSONObject r = only("{not json");
        assertEquals(-32700, r.getJSONObject("error").getInt("code"));
        assertTrue(r.isNull("id"));
    }

    @Test public void nonObjectAndEmptyBatchAreInvalidRequests() throws Exception {
        assertEquals(-32600, only("42").getJSONObject("error").getInt("code"));
        out.getBuffer().setLength(0);
        assertEquals(-32600, only("[]").getJSONObject("error").getInt("code"));
    }

    @Test public void batchesAreRefusedAsAWhole() throws Exception {
        JSONObject r = only("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"},{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}]");
        assertEquals(-32600, r.getJSONObject("error").getInt("code"));
        assertTrue(r.isNull("id"));
    }

    @Test public void toolCallReturnsContent() throws Exception {
        JSONObject res = only("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{\"say\":\"hola\"}}}").getJSONObject("result");
        assertFalse(res.getBoolean("isError"));
        JSONObject c = res.getJSONArray("content").getJSONObject(0);
        assertEquals("text", c.getString("type"));
        assertEquals("hola", c.getString("text"));
    }

    @Test public void toolCallWithoutArgumentsGetsEmptyObject() throws Exception {
        JSONObject res = only("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\"}}").getJSONObject("result");
        assertEquals("", res.getJSONArray("content").getJSONObject(0).getString("text"));
    }

    @Test public void imageContentKeepsMimeType() throws Exception {
        JSONArray c = only("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":{\"name\":\"picture\",\"arguments\":{}}}")
                .getJSONObject("result").getJSONArray("content");
        assertEquals("image", c.getJSONObject(0).getString("type"));
        assertEquals("image/png", c.getJSONObject(0).getString("mimeType"));
        assertEquals("AAAA", c.getJSONObject(0).getString("data"));
        assertEquals("text", c.getJSONObject(1).getString("type"));
    }

    @Test public void toolErrorIsAnErrorResultNotAProtocolError() throws Exception {
        JSONObject r = only("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"refuse\",\"arguments\":{}}}");
        assertFalse(r.has("error"));
        assertTrue(r.getJSONObject("result").getBoolean("isError"));
        assertEquals("not allowed", r.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"));
    }

    @Test public void crashIsAnErrorResultWithItsCause() throws Exception {
        JSONObject res = only("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":{\"name\":\"crash\",\"arguments\":{}}}").getJSONObject("result");
        assertTrue(res.getBoolean("isError"));
        assertTrue(res.getJSONArray("content").getJSONObject(0).getString("text").contains("IllegalStateException: boom"));
    }

    @Test public void unknownToolAndMissingNameAreInvalidParams() throws Exception {
        assertEquals(-32602, only("{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\",\"params\":{\"name\":\"nope\"}}").getJSONObject("error").getInt("code"));
        out.getBuffer().setLength(0);
        assertEquals(-32602, only("{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"tools/call\",\"params\":{}}").getJSONObject("error").getInt("code"));
    }

    @Test public void serveReadsUntilEndAndSkipsBlankLines() throws Exception {
        server.serve(new BufferedReader(new StringReader("\n{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}\n   \n{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}\n")));
        assertEquals(2, replies().size());
    }

    @Test public void everyReplyIsOneLine() throws Exception {
        server.handleLine("{\"jsonrpc\":\"2.0\",\"id\":13,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{\"say\":\"a\\nb\"}}}");
        String[] lines = out.toString().split("\n");
        assertEquals(1, lines.length);
        assertEquals("a\nb", new JSONObject(lines[0]).getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"));
    }
}
