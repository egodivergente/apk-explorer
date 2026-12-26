package com.egodivergente.apkexplorer;

import android.content.Context;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MCP server for agents, on stdio. Not an Android component: nothing is exported and the app keeps no Internet permission.
 * Whoever starts it already has a shell on the phone, with ADB from a computer or rish (Shizuku) from Termux:
 *
 * <pre>adb shell -T "CLASSPATH=$(pm path com.egodivergente.apkexplorer | head -n1 | cut -d: -f2) app_process / com.egodivergente.apkexplorer.Mcp"</pre>
 *
 * stdout carries only protocol messages; anything else, including stray prints, goes to stderr.
 */
public final class Mcp {
    private Mcp() { }

    public static void main(String[] args) throws Exception {
        OutputStreamWriter protocol = new OutputStreamWriter(new FileOutputStream(FileDescriptor.out), StandardCharsets.UTF_8);
        System.setOut(System.err);
        AgentPolicy policy;
        try { policy = AgentPolicy.parse(args); }
        catch (IllegalArgumentException e) { System.err.println(e.getMessage()); System.err.println(AgentPolicy.USAGE); System.exit(2); return; }
        if (policy.help) { System.err.println(AgentPolicy.USAGE); System.exit(0); return; }
        if (!policy.language.isEmpty()) Txt.use(policy.language);

        Looper.prepareMainLooper();
        Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        Context context = (Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
        AgentTools tools = new AgentTools(context, policy, new File(AgentSessions.ROOT));
        ExecutorService calls = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "mcp-call"); t.setDaemon(true); return t; });
        McpServer server = new McpServer(tools, new BufferedWriter(protocol), calls, BuildConfig.VERSION_NAME, AgentToolSpec.INSTRUCTIONS);
        System.err.println("apk-explorer mcp " + BuildConfig.VERSION_NAME + " ready · allowed: " + policy.describe());
        Thread input = new Thread(() -> {
            try { server.serve(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))); }
            catch (Exception e) { System.err.println("apk-explorer mcp: input closed: " + e); }
            // The client is gone: a session still running would keep its virtual display.
            tools.shutdown(25000);
            // Answers still on their way (a client may close its end right after asking) are sent before leaving.
            calls.shutdown();
            try { calls.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            System.exit(0);
        }, "mcp-stdin");
        input.start();
        Looper.loop();
    }
}
