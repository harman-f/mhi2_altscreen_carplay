package de.mibr.hmi;

/**
 * Status blocks of the menu: every status row is in exactly one of four states, OK, STALE, NA or ERROR.
 * The screen shows a short neutral text per state (labels of the registry); raw codes of the service, the broker
 * or a module go to the diagnostic log only, with distinct log codes for a service error and a parse error.
 * Java 1.2, no state.
 */
final class MibrStatusBlock {
    static final int OK=0,STALE=1,NA=2,ERROR=3;
    static final String[] NAMES={"OK","STALE","NA","ERROR"};

    private MibrStatusBlock(){}

    /**
     * State of a status source. present = the source exists, parsed = its value was understood,
     * ageMs = time since the source was refreshed (negative = unknown), staleAfterS = 0 means never stale.
     */
    static int state(boolean present,boolean parsed,long ageMs,int staleAfterS){
        if(!present)return NA;
        if(!parsed)return ERROR;
        if(staleAfterS>0&&ageMs>=0L&&ageMs>staleAfterS*1000L)return STALE;
        return OK;
    }

    /** Neutral text of a state, in the menu language (generated table, keys status.<STATE>). */
    static String label(int state){
        return MibrI18n.t("status."+NAMES[state]);
    }

    /** The one short text a status or readback row shows when the real state is not available. */
    static String unavailable(){return label(ERROR);}

    /** A service or broker answered with an error: the raw code goes to the log, the screen gets the neutral text. */
    static String serviceError(String source,String code){
        MibrSafeArea.diag("MIBR_STATUS_SERVICE_ERROR source="+source+" code="+code);
        return unavailable();
    }

    /** A reply could not be parsed: logged with its own code, same short text on the screen. */
    static String parseError(String source,String detail){
        MibrSafeArea.diag("MIBR_STATUS_PARSE_ERROR source="+source+(detail==null?"":" detail="+detail));
        return unavailable();
    }

    private static final java.util.Hashtable lastRaw=new java.util.Hashtable();
    /** A raw value from a module (for example the last_error code of the wireless status) that is kept off the screen; logged when it changes. */
    static void rawToLog(String source,String code){
        if(code==null||code.length()==0)return;
        synchronized(lastRaw){
            if(code.equals(lastRaw.get(source)))return;
            lastRaw.put(source,code);
        }
        MibrSafeArea.diag("MIBR_STATUS_RAW source="+source+" code="+code);
    }
}
