# Open source app: readable stack traces are worth more than shorter names.
-dontobfuscate

# Shizuku starts this class by name in its own process, with either constructor.
-keep class com.egodivergente.apkexplorer.ExplorerService { <init>(...); }
-keep class com.egodivergente.apkexplorer.IExplorer { *; }
-keep class com.egodivergente.apkexplorer.IExplorer$* { *; }

# Shell entry points: tests on a phone, and the MCP server for agents (see MCP.md).
-keep class com.egodivergente.apkexplorer.Engine { public static void main(java.lang.String[]); }
-keep class com.egodivergente.apkexplorer.Mcp { public static void main(java.lang.String[]); }

-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.**
-dontwarn moe.shizuku.**
