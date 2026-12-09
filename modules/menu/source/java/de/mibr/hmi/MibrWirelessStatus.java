package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * Read-only view of the native wireless module for the menu page: the status file the module's runtime writes
 * (/tmp/mibr-wireless.status: state, phase, phone, channel, receiver_pid, backend, capabilities, last_error; refreshed
 * every few seconds while the runtime lives) and the applied marker. Nothing is written here.
 */
final class MibrWirelessStatus {
    /** Host tests point these at temporary files. */
    static String path="/tmp/mibr-wireless.status";
    static String featuresDir="/mnt/app/root/mibr/config/features";
    static String markerName="mibr-wireless.enabled";
    /** A refreshed state older than this is not trusted (the runtime died without writing "stopped"). */
    static final long STALE_MS=20000L;
    /** What the control script can always do, before a runtime has written a status: render the policy file, forget the
     *  remembered phone, copy the logs. Rows that need more (disconnect, keys, touchpad, cursor speed, car-WLAN
     *  internet) appear only when the runtime reports the capability. */
    static final String DEFAULT_CAPS="policy,forget,logs";
    /** The phone name comes from the phone: bounded and stripped of control characters before it is shown. */
    static final int NAME_MAX=40;

    private MibrWirelessStatus(){}

    static final class Info {
        String state="",phase="",phone="",channel="",backend="",capabilities="",error="";
        boolean present,fresh;
        boolean has(String capability){
            String caps=capabilities.length()>0?capabilities:DEFAULT_CAPS;
            int from=0;
            while(from<=caps.length()){
                int comma=caps.indexOf(',',from);
                if(comma<0)comma=caps.length();
                if(caps.substring(from,comma).equals(capability))return true;
                from=comma+1;
            }
            return false;
        }
    }

    static String clean(String value,int max){
        StringBuffer b=new StringBuffer();
        for(int i=0;i<value.length()&&b.length()<max;i++){
            char c=value.charAt(i);
            if(c>=' '&&c!=127)b.append(c);
        }
        return b.toString();
    }

    static Info read(){
        Info info=new Info();
        File f=new File(path);
        long length=f.length();
        if(length<=0L||length>1024L)return info;
        FileInputStream in=null;
        try{
            byte[] b=new byte[(int)length];
            in=new FileInputStream(f);
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            String text=new String(b,0,n,"UTF-8");
            int from=0;
            while(from<text.length()){
                int nl=text.indexOf('\n',from);
                if(nl<0)nl=text.length();
                String line=text.substring(from,nl);
                from=nl+1;
                int eq=line.indexOf('=');
                if(eq<=0)continue;
                String key=line.substring(0,eq),value=line.substring(eq+1);
                if(key.equals("state"))info.state=clean(value,16);
                else if(key.equals("phase"))info.phase=clean(value,16);
                else if(key.equals("phone"))info.phone=clean(value,NAME_MAX);
                else if(key.equals("channel"))info.channel=clean(value,4);
                else if(key.equals("backend"))info.backend=clean(value,16);
                else if(key.equals("capabilities"))info.capabilities=clean(value,200);
                else if(key.equals("last_error"))info.error=clean(value,60);
            }
            info.present=true;
            long age=System.currentTimeMillis()-f.lastModified();
            info.fresh=age<=STALE_MS;
        }catch(Throwable t){
            return new Info();
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
        return info;
    }

    /** The module's applied state (marker "1"): what btstack, the HMI jars and the runtime were started with. */
    static boolean applied(){
        File f=new File(featuresDir,markerName);
        long length=f.length();
        if(length<=0L||length>8L)return false;
        FileInputStream in=null;
        try{
            byte[] b=new byte[(int)length];
            in=new FileInputStream(f);
            int n=in.read(b);
            return n>0&&b[0]=='1';
        }catch(Throwable t){
            return false;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
    }

    /** True while a fresh status says a phone is connected. */
    static boolean connected(Info info){return info.present&&info.fresh&&"connected".equals(info.state);}

    /** The state that is believed: error and stopped are final states nobody refreshes, the others only while fresh. */
    static String believed(Info info){
        boolean last="error".equals(info.state)||"stopped".equals(info.state);
        return info.present&&(info.fresh||last)?info.state:"";
    }

    /** The text of the overall status row: off / restart needed / starting / ready / connected / error. */
    static String text(boolean switchOn,Info info){
        boolean applied=applied();
        if(!switchOn&&!applied)return MibrI18n.pick("Aus","Off");
        if(switchOn!=applied)return MibrI18n.pick("Neustart nötig","Restart needed");
        String state=believed(info);
        if("connected".equals(state))return MibrI18n.pick("Verbunden","Connected");
        if("ready".equals(state))return MibrI18n.pick("Bereit, wartet auf iPhone","Ready, waiting for iPhone");
        if("starting".equals(state))return MibrI18n.pick("Startet","Starting");
        if("error".equals(state)){
            MibrStatusBlock.rawToLog("wireless.status",info.error);
            return MibrI18n.pick("Fehler","Error");
        }
        if("stopped".equals(state))return MibrI18n.pick("Gestoppt","Stopped");
        return MibrStatusBlock.label(MibrStatusBlock.STALE);
    }

    /** Four-state view of the status file (registry row wireless.status): NA = no file, ERROR = module reports an error, STALE = not refreshed, else OK. */
    static int state(Info info){
        if(!info.present)return MibrStatusBlock.NA;
        if("error".equals(info.state))return MibrStatusBlock.ERROR;
        return info.fresh||"stopped".equals(info.state)?MibrStatusBlock.OK:MibrStatusBlock.STALE;
    }

    /** Connection phase: Bluetooth, iAP2, WLAN, session; "-" when none is reported (or the state is not believed). */
    static String phaseText(Info info){
        if(believed(info).length()==0||"stopped".equals(info.state)||"error".equals(info.state))return "-";
        String p=info.phase;
        if("bluetooth".equals(p))return "Bluetooth";
        if("iap2".equals(p))return "iAP2";
        if("wlan".equals(p))return "WLAN";
        if("session".equals(p))return MibrI18n.pick("Sitzung","Session");
        if("streaming".equals(p))return "Streaming";
        return "-";
    }
    /** Name of the connected iPhone, "-" when none is connected. */
    static String phoneText(Info info){
        return connected(info)&&info.phone.length()>0?info.phone:"-";
    }
    static String channelText(Info info){
        return connected(info)&&info.channel.length()>0?info.channel:"-";
    }
    static String errorText(Info info){
        if(!(info.present&&info.error.length()>0))return "-";
        MibrStatusBlock.rawToLog("wireless.error",info.error);   // beta9: the raw code is only in the log
        return MibrI18n.pick("Fehler (siehe Log)","Error (see log)");
    }
}
