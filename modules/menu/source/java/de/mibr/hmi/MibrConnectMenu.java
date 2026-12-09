package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * The Connect page (beta9, module "connect"): availability of its rows and the read-only status rows.
 * The page and its rows exist only while the module marker is installed. The status rows read /tmp/mibr-connect.status
 * (written by connect-apply.ksh status): fixed words only, mapped to the texts of the registry (generated i18n table);
 * an unknown word is shown as the neutral error state, the raw value goes to the log. Java 1.2, no state besides the host-test paths.
 */
final class MibrConnectMenu {
    private MibrConnectMenu(){}
    /** Module marker written by connect-module.ksh install (flash); host tests reassign the paths. */
    static String markerPath="/mnt/app/root/mibr/modules/connect.installed";
    static String statusPath="/tmp/mibr-connect.status";
    static String restartPath="/tmp/mibr-connect.restart-needed";
    static final long STALE_MS=600000L;
    /** Menu page id the next menu open starts on (set by the Connect tile long press), consumed by the menu model; null = root. */
    static volatile String startPage;
    private static final String[] STATUS={"connect.status.server","connect.status.registration","connect.status.error","connect.restart_hint"};
    private static final String[] OPTIONS_ROWS={"connect.local_server","connect.hosts_redirect","connect.nossl","connect.wizard_filter"};
    private static final String[] MIRRORS={"traffic.live","fuel.online","streetview.enabled","earth.enabled"};

    private static boolean in(String[] list,String id){
        for(int i=0;i<list.length;i++)if(list[i].equals(id))return true;
        return false;
    }
    static boolean isOptionsRow(String id){return in(OPTIONS_ROWS,id);}
    static boolean isStatus(String id){return in(STATUS,id);}
    static boolean known(String id){
        return "connect".equals(id)||isOptionsRow(id)||isStatus(id)||in(MIRRORS,id)||"navi.quick".equals(id);
    }
    static boolean installed(){return new File(markerPath).exists();}

    /** Rows of the page exist with the module; the Earth-related ones also need the gate module, the experimental one the expert mode. */
    static boolean available(String id){
        if(!installed())return false;
        if(isOptionsRow(id))return MibrTrafficOptions.available();
        if("navi.quick".equals(id))return MibrExpert.on()&&new File(MibrMenuFunctions.googleEarthGate).exists();
        if("fuel.online".equals(id)||"streetview.enabled".equals(id)||"earth.enabled".equals(id))return new File(MibrMenuFunctions.googleEarthGate).exists();
        return true;
    }

    /** Label key of an on/off value of an options row (generated table). */
    static String valueKey(String value){return "on".equals(value)?"common.on":"common.off";}

    /** Text behind a status row title (": <state text>"), empty for every other row. */
    static String suffix(String id){
        if(!isStatus(id))return "";
        if("connect.restart_hint".equals(id)){
            String v=read(restartPath,"pending");
            return ": "+MibrI18n.t(id+(v==null?".na":".st.yes"));
        }
        String key=id.substring("connect.status.".length());
        File f=new File(statusPath);
        String v=read(statusPath,key);
        if(v==null)return ": "+MibrI18n.t(id+".na");
        if(f.lastModified()>0L&&System.currentTimeMillis()-f.lastModified()>STALE_MS)return ": "+MibrStatusBlock.label(MibrStatusBlock.STALE);
        String text=MibrI18n.t(id+".st."+v);
        if(text.length()==0){
            MibrStatusBlock.rawToLog(id,v);
            return ": "+MibrStatusBlock.label(MibrStatusBlock.ERROR);
        }
        return ": "+text;
    }

    /** Value of "key=" in a small key=value file, or null (missing file, missing key). */
    private static String read(String path,String key){
        FileInputStream in=null;
        try{
            File f=new File(path);
            if(!f.exists()||f.length()>4096L)return null;
            in=new FileInputStream(f);
            byte[] b=new byte[(int)f.length()];
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            String text="\n"+new String(b,0,n,"UTF-8");
            int pos=text.indexOf("\n"+key+"=");
            if(pos<0)return null;
            int end=text.indexOf('\n',pos+1);
            if(end<0)end=text.length();
            return text.substring(pos+key.length()+2,end).trim();
        }catch(Throwable t){
            return null;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
    }
}
