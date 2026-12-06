package de.mibr.hmi;

import java.io.File;
import java.util.Hashtable;

/**
 * Logic of the "Wireless CarPlay (Beta)" page that is not layout: which rows exist right now, their dynamic text and what
 * the action rows do. The page talks to the module through a narrow contract only: the status file (state, channel,
 * backend, capabilities, last_error), the broker (the option switches and WIRELESS_CTL with the fixed verbs
 * collect-logs / disconnect / forget of mibr-wireless.ksh) and, for the two rows a backend keeps inside the HMI process,
 * the {@link MibrWirelessBackend} adapter named by the status file. Rows a backend cannot serve are hidden by its
 * capabilities line.
 */
final class MibrWirelessMenu {
    /** Host tests point this at a temporary file. */
    static String scriptPath="/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh";
    private static final long CONFIRM_MS=6000L;
    private static final Hashtable messages=new Hashtable();
    private static MibrWirelessBackend omonob;
    private static long forgetArmedAt=-1L;
    /** Host tests install a fake backend here (null: choose by the status file). */
    static MibrWirelessBackend forcedBackend;

    private MibrWirelessMenu(){}

    static boolean installed(){return new File(scriptPath).isFile();}
    /** The user's choice of row 1: broker readback once known, else the file the broker wrote. */
    static boolean switchOn(){
        MibrDurableSwitch sw=MibrDurableSwitch.WIRELESS;
        return "on".equals(sw.revision()!=null?sw.value():sw.persistedValue());
    }

    /** The adapter for the backend the status file names; null for a backend without an HMI side (or unknown). */
    static synchronized MibrWirelessBackend backend(MibrWirelessStatus.Info info){
        if(forcedBackend!=null)return forcedBackend;
        if("omonob".equals(info.backend)){
            if(omonob==null)omonob=new MibrWirelessBackendOmonob();
            return omonob;
        }
        return null;
    }

    /** Capability a row needs, or null when the row needs none. */
    private static String capability(String id){
        if(id.equals("wireless.auto"))return "auto";
        if(id.equals("wireless.memory"))return "memory";
        if(id.equals("wireless.forget"))return "forget";
        if(id.equals("wireless.disconnect"))return "disconnect";
        if(id.equals("wireless.alt111"))return "alt111";
        if(id.equals("wireless.touch")||id.equals("wireless.touch.hint"))return "touch";
        if(id.equals("wireless.keys"))return "cluster_keys";
        if(id.equals("wireless.hotspot"))return "hotspot_auto";
        if(id.equals("wireless.internet"))return "hotspot_internet";
        if(id.equals("wireless.logs"))return "logs";
        return null;
    }
    private static boolean backendRow(String id){
        return id.equals("wireless.auto")||id.equals("wireless.memory")||id.equals("wireless.forget");
    }

    /** Menu entries of the module exist only while the module is installed; rows below the first only while it is on. */
    static boolean available(String id){
        if(!id.startsWith("wireless"))return true;
        if(!installed())return false;
        if(id.equals("wireless_cp")||id.equals("wireless")||id.equals("wireless.hint"))return true;
        if(!switchOn())return false;
        if(id.equals("wireless.status"))return true;
        MibrWirelessStatus.Info info=MibrWirelessStatus.read();
        String cap=capability(id);
        if(cap!=null&&!info.has(cap))return false;
        if(backendRow(id)&&backend(info)==null)return false;
        if(id.equals("wireless.disconnect"))return MibrWirelessStatus.connected(info);
        return true;
    }

    /** Text appended to a row's title (status value, outcome of the last tap, "available after restart"). */
    static String suffix(String id){
        if(!id.startsWith("wireless."))return "";
        if(id.equals("wireless.status"))return ": "+MibrWirelessStatus.text(switchOn(),MibrWirelessStatus.read());
        String m=message(id);
        if(m!=null)return ": "+m;
        if(id.equals("wireless.auto")||id.equals("wireless.memory")){
            MibrWirelessBackend b=backend(MibrWirelessStatus.read());
            if(b!=null&&!b.ready())return MibrI18n.pick(" (nach Neustart verfügbar)"," (available after restart)");
        }
        return "";
    }

    static synchronized String message(String id){return (String)messages.get(id);}
    static synchronized void message(String id,String text){if(text==null)messages.remove(id);else messages.put(id,text);}
    static synchronized void resetMessages(){messages.clear();forgetArmedAt=-1L;}

    /** Row key (popup model) of a backend-owned checkbox -> its value now. */
    static boolean backendValue(int key){
        MibrWirelessBackend b=backend(MibrWirelessStatus.read());
        if(b==null)return false;
        return key==MibrPopupEditorModel.WL_AUTO?b.autoConnect():b.rememberPhone();
    }
    /** True while the row can be changed (the backend's HMI side is loaded). */
    static boolean backendReady(){
        MibrWirelessBackend b=backend(MibrWirelessStatus.read());
        return b!=null&&b.ready();
    }
    static boolean setBackend(int key,boolean on){
        MibrWirelessBackend b=backend(MibrWirelessStatus.read());
        if(b==null)return false;
        return key==MibrPopupEditorModel.WL_AUTO?b.setAutoConnect(on):b.setRememberPhone(on);
    }

    static String idForVerb(String verb){
        if("collect-logs".equals(verb))return "wireless.logs";
        if("disconnect".equals(verb))return "wireless.disconnect";
        return "wireless.forget";
    }

    /** Tap on an action row. The broker is reached through the session; null session: not available. */
    static void perform(String id,MibrV3Session v3){
        if(id.equals("wireless.disconnect")){
            MibrWirelessBackend b=backend(MibrWirelessStatus.read());
            if(b!=null&&b.disconnect()){message(id,MibrI18n.pick("getrennt","disconnected"));return;}
            send(id,"disconnect",v3);
        }else if(id.equals("wireless.logs")){
            send(id,"collect-logs",v3);
        }else if(id.equals("wireless.forget")){
            long now=System.currentTimeMillis();
            if(forgetArmedAt<0L||now-forgetArmedAt<0L||now-forgetArmedAt>CONFIRM_MS){
                forgetArmedAt=now;
                message(id,MibrI18n.pick("zur Bestätigung nochmal tippen","tap again to confirm"));
                return;
            }
            forgetArmedAt=-1L;
            send(id,"forget",v3);
        }
    }
    private static void send(String id,String verb,MibrV3Session v3){
        if(v3==null){message(id,MibrI18n.pick("nicht verfügbar","not available"));return;}
        v3.wirelessCtl(verb);
    }
}
