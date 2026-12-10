package de.mibr.hmi;

import java.io.File;
import java.util.Hashtable;

/**
 * Logic of the "Wireless CarPlay (Beta)" pages that is not layout: which rows and sub-pages exist right now, their
 * dynamic text and what the action rows do. The pages talk to the native module through a narrow contract only: the
 * status file (state, phase, phone, channel, capabilities, last_error), the broker (the option switches and
 * WIRELESS_CTL with the fixed verbs collect-logs / disconnect / forget of mibr-wireless.ksh). Rows the module cannot serve
 * yet are hidden by its capabilities line; a sub-page without a visible row is hidden too.
 *
 * Pages: wireless_status (status rows), wireless_conn (switch, USB, auto-connect, disconnect, forget), wireless_ctl
 * (console keys, touchpad mode, cursor speed), wireless_net (car-WLAN internet), wireless_diag (logs, debug level).
 */
final class MibrWirelessMenu {
    /** Host tests point this at a temporary file. */
    static String scriptPath="/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless.ksh";
    private static final long CONFIRM_MS=6000L;
    private static final Hashtable messages=new Hashtable();
    private static long forgetArmedAt=-1L;

    private MibrWirelessMenu(){}

    static boolean installed(){return new File(scriptPath).isFile();}
    /** The user's choice of the master switch: broker readback once known, else the file the broker wrote. */
    static boolean switchOn(){
        MibrDurableSwitch sw=MibrDurableSwitch.WIRELESS;
        return "on".equals(sw.revision()!=null?sw.value():sw.persistedValue());
    }

    /** Capability a row needs, or null when the row needs none. */
    private static String capability(String id){
        if(id.equals("wireless.usb")||id.equals("wireless.auto")||id.equals("wireless.debug"))return "policy";
        if(id.equals("wireless.forget"))return "forget";
        if(id.equals("wireless.disconnect"))return "disconnect";
        if(id.equals("wireless.keys"))return "keys";
        if(id.equals("wireless.padmode"))return "touchpad";
        if(id.equals("wireless.speed"))return "cursor_speed";
        if(id.equals("wireless.internet"))return "hotspot_internet";
        if(id.equals("wireless.logs"))return "logs";
        return null;
    }
    /** Rows that are shown whether or not the module is switched on (logs help to find out why it does not start). */
    private static boolean alwaysRow(String id){
        return id.equals("wireless")||id.equals("wireless.hint")||id.equals("wireless.logs");
    }
    private static boolean statusRow(String id){
        return id.equals("wireless.status")||id.equals("wireless.phase")||id.equals("wireless.phone")||
            id.equals("wireless.channel")||id.equals("wireless.error");
    }
    private static boolean page(String id){
        return id.equals("wireless_cp")||id.equals("wireless_status")||id.equals("wireless_conn")||id.equals("wireless_ctl")||
            id.equals("wireless_net")||id.equals("wireless_diag");
    }
    /** The rows of a sub-page that need no switch (see alwaysRow); used to decide whether the page can be empty. */
    private static String[] rowsOf(String pageId){
        if(pageId.equals("wireless_ctl"))return new String[]{"wireless.keys","wireless.padmode","wireless.speed"};
        if(pageId.equals("wireless_net"))return new String[]{"wireless.internet"};
        if(pageId.equals("wireless_diag"))return new String[]{"wireless.logs","wireless.debug"};
        return null;
    }

    /** Menu entries of the module exist only while the module is installed; rows below the first only while it is on. */
    static boolean available(String id){
        if(id.startsWith("cp."))return cpAvailable(id);
        if(!id.startsWith("wireless"))return true;
        if(!installed())return false;
        if(id.equals("wireless_cp")||id.equals("wireless_status")||id.equals("wireless_conn")||statusRow(id))return true;
        if(alwaysRow(id))return true;
        MibrWirelessStatus.Info info=MibrWirelessStatus.read();
        String[] rows=rowsOf(id);
        if(rows!=null){
            for(int i=0;i<rows.length;i++)if(available(rows[i]))return true;
            return false;
        }
        if(!switchOn())return false;
        String cap=capability(id);
        if(cap!=null&&!info.has(cap))return false;
        if(id.equals("wireless.disconnect"))return MibrWirelessStatus.connected(info);
        return true;
    }

    /**
     * Rows of the "CarPlay" page. "cp.wireless" and "cp.forget" mirror the rows of the Wireless pages (same switch, same action,
     * one implementation); follow, frame rate, AltScreen and zoom need the installed module that is switched on; the two
     * cockpit adapters (calls, title and cover) and the cockpit phone choice (MibrNativePhone) work with wired and wireless CarPlay alike and are always shown.
     */
    private static boolean cpAvailable(String id){
        if(id.equals("cp.calls")||id.equals("cp.cover")||id.equals("cp.phone"))return true;
        if(id.equals("cp.wireless"))return available("wireless");
        if(id.equals("cp.forget"))return available("wireless.forget");
        return installed()&&switchOn();
    }
    /** The Wireless-page row a CarPlay-page mirror stands for (same id for every other row). */
    private static String canon(String id){
        return id.equals("cp.forget")?"wireless.forget":id;
    }

    /** Text appended to a row's title (status value, outcome of the last tap). */
    static String suffix(String id){
        id=canon(id);
        if(!id.startsWith("wireless."))return "";
        MibrWirelessStatus.Info info=MibrWirelessStatus.read();
        if(id.equals("wireless.status"))return ": "+MibrWirelessStatus.text(switchOn(),info);
        if(id.equals("wireless.phase"))return ": "+MibrWirelessStatus.phaseText(info);
        if(id.equals("wireless.phone"))return ": "+MibrWirelessStatus.phoneText(info);
        if(id.equals("wireless.channel"))return ": "+MibrWirelessStatus.channelText(info);
        if(id.equals("wireless.error"))return ": "+MibrWirelessStatus.errorText(info);
        String m=message(id);
        if(m!=null)return ": "+m;
        return "";
    }

    static synchronized String message(String id){return (String)messages.get(id);}
    static synchronized void message(String id,String text){if(text==null)messages.remove(id);else messages.put(id,text);}
    static synchronized void resetMessages(){messages.clear();forgetArmedAt=-1L;}

    static String idForVerb(String verb){
        if("collect-logs".equals(verb))return "wireless.logs";
        if("disconnect".equals(verb))return "wireless.disconnect";
        return "wireless.forget";
    }

    /** Tap on an action row. The broker is reached through the session; null session: not available. */
    static void perform(String id,MibrV3Session v3){
        id=canon(id);
        if(id.equals("wireless.disconnect")){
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
