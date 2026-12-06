package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * Read-only view of the wireless module for the menu page: the status file the module's runtime writes
 * (/tmp/mibr-wireless.status: state, channel, receiver_pid, backend, capabilities, last_error; refreshed every few
 * seconds while the runtime lives) and the applied marker. Nothing is written here.
 */
final class MibrWirelessStatus {
    /** Host tests point these at temporary files. */
    static String path="/tmp/mibr-wireless.status";
    static String featuresDir="/mnt/app/root/mibr/config/features";
    static String markerName="mibr-wireless.enabled";
    /** A refreshed state older than this is not trusted (the runtime died without writing "stopped"). */
    static final long STALE_MS=20000L;
    /** What every backend does: the option files and the log copy. Backend-specific rows need an explicit capability. */
    static final String DEFAULT_CAPS="alt111,touch,cluster_keys,hotspot_auto,hotspot_internet,logs";

    private MibrWirelessStatus(){}

    static final class Info {
        String state="",channel="",backend="",capabilities="",error="";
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
            String text=new String(b,0,n,"US-ASCII");
            int from=0;
            while(from<text.length()){
                int nl=text.indexOf('\n',from);
                if(nl<0)nl=text.length();
                String line=text.substring(from,nl);
                from=nl+1;
                int eq=line.indexOf('=');
                if(eq<=0)continue;
                String key=line.substring(0,eq),value=line.substring(eq+1);
                if(key.equals("state"))info.state=value;
                else if(key.equals("channel"))info.channel=value;
                else if(key.equals("backend"))info.backend=value;
                else if(key.equals("capabilities"))info.capabilities=value;
                else if(key.equals("last_error"))info.error=value;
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

    /** The text of the status row: off / restart needed / starting / ready / connected / error, plus the hotspot channel. */
    static String text(boolean switchOn,Info info){
        boolean applied=applied();
        if(!switchOn&&!applied)return MibrI18n.pick("Aus","Off");
        if(switchOn!=applied)return MibrI18n.pick("Neustart nötig","Restart needed");
        /* error and stopped are final states nobody refreshes; the others are only believed while they are fresh */
        boolean last="error".equals(info.state)||"stopped".equals(info.state);
        String state=info.present&&(info.fresh||last)?info.state:"";
        String channel=info.channel.length()>0?MibrI18n.pick(", Hotspot-Kanal ",", hotspot channel ")+info.channel:"";
        if("connected".equals(state))return MibrI18n.pick("Verbunden","Connected")+channel;
        if("ready".equals(state))return MibrI18n.pick("Bereit, wartet auf iPhone","Ready, waiting for iPhone")+channel;
        if("starting".equals(state))return MibrI18n.pick("Startet, wartet auf Hotspot","Starting, waiting for hotspot")+channel;
        if("error".equals(state))
            return MibrI18n.pick("Fehler","Error")+(info.error.length()>0?" ("+info.error+")":"")+channel;
        if("stopped".equals(state))return MibrI18n.pick("Gestoppt","Stopped");
        return MibrI18n.pick("Status unbekannt","Status unknown");
    }
}
