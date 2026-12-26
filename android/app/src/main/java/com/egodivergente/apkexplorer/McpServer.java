package com.egodivergente.apkexplorer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Model Context Protocol over stdio: one JSON-RPC 2.0 message per line in, one per line out, no batches. Only tools, no resources or
 * prompts. Tool calls run on the executor so a long one (waiting for a session) never holds up a ping. Plain Java,
 * tested on the JVM; the Android side is {@link AgentTools} and the entry point {@link Mcp}.
 */
final class McpServer {
    static final List<String> VERSIONS = Arrays.asList("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05");

    interface Tools {
        JSONArray list() throws JSONException;
        /** Throws {@link UnknownTool} for a name it does not have; any other exception becomes an error result. */
        Result call(String name, JSONObject arguments) throws Exception;
    }

    static final class UnknownTool extends Exception { UnknownTool(String name) { super("Unknown tool: " + name); } }

    /** An error the agent can act on (bad argument, app not allowed…): shown as an error result, not a protocol error. */
    static final class ToolError extends Exception { ToolError(String message) { super(message); } }

    static final class Result {
        final JSONArray content = new JSONArray();
        boolean error;

        static Result text(String text) { return new Result().addText(text); }
        static Result json(JSONObject o) { return new Result().addText(o.toString()); }
        static Result failure(String text) { Result r = text(text); r.error = true; return r; }

        Result addText(String text) {
            try { content.put(new JSONObject().put("type", "text").put("text", text)); } catch (JSONException e) { throw new IllegalStateException(e); }
            return this;
        }
        Result addImage(String base64, String mimeType) {
            try { content.put(new JSONObject().put("type", "image").put("data", base64).put("mimeType", mimeType)); } catch (JSONException e) { throw new IllegalStateException(e); }
            return this;
        }
        JSONObject toJson() throws JSONException { return new JSONObject().put("content", content).put("isError", error); }
    }

    private final Tools tools;
    private final Writer out;
    private final Executor executor;
    private final JSONObject serverInfo;
    private final String instructions;

    McpServer(Tools tools, Writer out, Executor executor, String version, String instructions) {
        this.tools = tools; this.out = out; this.executor = executor; this.instructions = instructions;
        try { serverInfo = new JSONObject().put("name", "apk-explorer").put("title", "APK Explorer").put("version", version); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }

    /** Reads until the client closes its end. */
    void serve(BufferedReader in) throws IOException {
        String line;
        while ((line = in.readLine()) != null) if (!line.trim().isEmpty()) handleLine(line);
    }

    void handleLine(String line) {
        Object message;
        try { message = new JSONTokener(line).nextValue(); }
        catch (JSONException e) { send(error(null, -32700, "Parse error")); return; }
        // Batches were dropped from MCP in 2025-06-18 and no client sends them; answering their members one by one
        // would not be valid JSON-RPC either, so they are refused as a whole.
        if (message instanceof JSONArray) { send(error(null, -32600, "Batch requests are not supported")); return; }
        handle(message);
    }

    private void handle(Object message) {
        if (!(message instanceof JSONObject)) { send(error(null, -32600, "Invalid Request")); return; }
        JSONObject m = (JSONObject) message;
        Object id = m.opt("id");
        String method = m.optString("method", "");
        if (method.isEmpty()) {
            // A response to a request we never send, or garbage: answer only what has an id.
            if (id != null && !m.has("result") && !m.has("error")) send(error(id, -32600, "Invalid Request"));
            return;
        }
        if (id == null) return; // notifications: initialized, cancelled… nothing to answer
        JSONObject params = m.optJSONObject("params");
        if (params == null) params = new JSONObject();
        try {
            switch (method) {
                case "initialize": send(result(id, initialize(params))); return;
                case "ping": send(result(id, new JSONObject())); return;
                case "tools/list": send(result(id, new JSONObject().put("tools", tools.list()))); return;
                case "tools/call": call(id, params); return;
                default: send(error(id, -32601, "Method not found: " + method));
            }
        } catch (JSONException e) {
            send(error(id, -32603, "Internal error"));
        }
    }

    private JSONObject initialize(JSONObject params) throws JSONException {
        String asked = params.optString("protocolVersion", "");
        JSONObject r = new JSONObject().put("protocolVersion", VERSIONS.contains(asked) ? asked : VERSIONS.get(0))
                .put("capabilities", new JSONObject().put("tools", new JSONObject().put("listChanged", false)))
                .put("serverInfo", serverInfo);
        if (instructions != null && !instructions.isEmpty()) r.put("instructions", instructions);
        return r;
    }

    private void call(Object id, JSONObject params) {
        String name = params.optString("name", "");
        JSONObject arguments = params.optJSONObject("arguments");
        JSONObject args = arguments == null ? new JSONObject() : arguments;
        if (name.isEmpty()) { send(error(id, -32602, "Missing tool name")); return; }
        executor.execute(() -> {
            try {
                send(result(id, tools.call(name, args).toJson()));
            } catch (UnknownTool e) {
                send(error(id, -32602, e.getMessage()));
            } catch (ToolError e) {
                send(resultOrInternal(id, Result.failure(e.getMessage())));
            } catch (Throwable e) {
                String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + e.getMessage();
                send(resultOrInternal(id, Result.failure(Txt.t("Fallo del motor: ", "Engine failure: ") + detail)));
            }
        });
    }

    private JSONObject resultOrInternal(Object id, Result r) {
        try { return result(id, r.toJson()); } catch (JSONException e) { return error(id, -32603, "Internal error"); }
    }

    private static JSONObject result(Object id, JSONObject result) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result);
    }

    private static JSONObject error(Object id, int code, String message) {
        try {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id == null ? JSONObject.NULL : id)
                    .put("error", new JSONObject().put("code", code).put("message", message));
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    /** One line per message; the lock keeps answers from concurrent tool calls from interleaving. */
    private void send(JSONObject message) {
        synchronized (out) {
            try { out.write(message.toString()); out.write('\n'); out.flush(); }
            catch (IOException e) { System.err.println("apk-explorer mcp: cannot write: " + e.getMessage()); }
        }
    }
}
