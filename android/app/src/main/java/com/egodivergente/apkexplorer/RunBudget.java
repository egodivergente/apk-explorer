package com.egodivergente.apkexplorer;

/**
 * When an automatic run is over although there is more to look at: exactly at the maximum the person chose, or when a long
 * while goes by without a single new screen. A run that keeps finding screens is never cut short.
 */
public final class RunBudget {
    static final long STALL_MS=8*60*1000L;
    static final int STALL_ACTIONS=160;
    private final int limit;
    private long progressAt;
    private int progressActions;

    /** {@code limit}: captures in the whole session, those of a resumed one included. */
    RunBudget(int limit,long now,int actions){this.limit=limit;progressAt=now;progressActions=actions;}

    void newScreen(long now,int actions){progressAt=now;progressActions=actions;}
    boolean full(int captured){return captured>=limit;}
    String fullReason(){return Txt.t("límite de capturas (","capture limit (")+limit+")";}
    /** Why the run is not getting anywhere, or "". */
    String stalled(long now,int actions){
        if(now-progressAt>=STALL_MS)return STALL_MS/60000+Txt.t(" minutos sin pantallas nuevas"," minutes without new screens");
        if(actions-progressActions>=STALL_ACTIONS)return STALL_ACTIONS+Txt.t(" acciones seguidas sin pantallas nuevas"," actions in a row without new screens");
        return "";
    }
}
