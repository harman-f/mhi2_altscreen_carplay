package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.zip.CRC32;

/**
 * Live traffic limits in the in-car menu (Netzwerk page): interval, daily and monthly request limit, daily MB limit, TFP profile.
 *
 * The values live in /fs/sda0/mibr-config/options.conf (MIBR_OPTIONS/1, key=value, last line crc32=hhhhhhhh over everything before it,
 * the same file the HTML configurator exports); the telemetry service mibmqtt reads it only at its start.
 * The HMI never writes the SD card (it may be mounted read-only): set() builds the complete new file (other lines kept, key replaced
 * or appended, crc32 recomputed) and puts it into the RAM request file /tmp/mibr-traffic-options.new. The telemetry supervisor
 * (mibr-telemetry.ksh) copies it to options.conf with the SD card remounted writable and restarts mibmqtt without counting a crash.
 * The rows exist only while the telemetry switch is on and its SD directory is there (without the supervisor nobody would apply the request).
 * Java 1.2 syntax, everything bounded, errors swallowed.
 */
final class MibrTrafficOptions {
    static String requestPath="/tmp/mibr-traffic-options.new";
    /** Receipt of the options applier (the telemetry supervisor): MIBR_OPTIONS_ACK/1, generation, result, request_crc, keys. */
    static String ackPath="/tmp/mibr-options.ack";
    static final int ACK_NONE=0,ACK_PENDING=1,ACK_OK=2,ACK_REJECTED=3,ACK_SD_FAIL=4;
    /** crc32 line of the request this HMI wrote last (matches request_crc of the ack), or null. */
    private static String lastCrc;
    static final String[] KEYS={"telemetry_traffic_interval_min","telemetry_traffic_daily","telemetry_traffic_monthly","telemetry_traffic_mb","telemetry_traffic_tfp_profile","telemetry_fuel_type","telemetry_streetview_radius_m","telemetry_traffic_incidents_every","telemetry_connect_server","connect_hosts","connect_nossl","connect_wizard_filter","connect_pin","nav_destinations_ha"};
    static final String[] DEFAULTS={"7","400","2400","30","b","e10","150","3","off","off","off","off","1234","off"};
    static final String[][] OPTIONS={
        {"5","7","10","15","20","30","45","60"},
        {"10","50","100","200","300","400","500"},
        {"100","500","1000","1500","2000","2400","2500"},
        {"5","10","20","30","50","100","200","500"},
        {"b","a","ab","sec","los"},
        {"e10","e5","diesel"},
        {"20","50","100","150","200","300","400","500"},
        {"0","1","2","3","4","5","6"},
        {"on","off"},{"on","off"},{"on","off"},{"on","off"},
        {"1234","0000","1111","2580","4321","1357","2468","9999"},
        {"on","off"}};
    /** Slot of the Connect wizard PIN (not contiguous with the others: the key after the connect rows belongs to WLAN with SIM). */
    static final int PIN_SLOT=12,NAV_DEST_SLOT=13;
    private static final int FILE_MAX=16384;
    /** Host tests: 1 = rows available, 0 = not, -1 = the real switch and directory. */
    static int availableOverride=-1;

    private MibrTrafficOptions(){}

    /** 0..4 for the five rows, else -1. */
    static int slot(int key){
        if(key==MibrPopupEditorModel.CONNECT_PIN)return PIN_SLOT;
        if(key==MibrPopupEditorModel.NAV_DEST_HA)return NAV_DEST_SLOT;
        int s=key-MibrPopupEditorModel.NET_TR_INTERVAL;
        return s>=0&&s<PIN_SLOT?s:-1;   // slots 0..11 are contiguous virtual keys; the PIN row has its own key
    }
    static boolean isRow(String id){
        return "traffic.interval".equals(id)||"traffic.daily".equals(id)||"traffic.monthly".equals(id)||"traffic.mb".equals(id)||"traffic.profile".equals(id)
            ||"fuel.type".equals(id)||"streetview.radius".equals(id)||"traffic.incidents".equals(id)||"nav.destinations_ha".equals(id)||MibrConnectMenu.isOptionsRow(id);
    }
    /** Rows are offered while the supervisor that applies them is on. */
    static boolean available(){
        if(availableOverride>=0)return availableOverride==1;
        return MibrTrafficStatus.dirExists()&&"on".equals(MibrDurableSwitch.TELEMETRY.persistedValue());
    }
    static String[] options(int key){
        int s=slot(key);
        return s<0?new String[0]:OPTIONS[s];
    }
    static String defaultValue(int key){
        int s=slot(key);
        return s<0?null:DEFAULTS[s];
    }

    /** Shown value: a request not yet applied wins, else options.conf, else the default; a value that is not valid is the default. */
    static String value(int key){
        int s=slot(key);
        if(s<0)return null;
        try{
            String text=read(requestPath);
            if(text==null||!text.startsWith("MIBR_OPTIONS/1"))text=read(MibrTrafficStatus.optionsPath);
            String v=lineValue(text,KEYS[s]);
            if(v==null)return DEFAULTS[s];
            if(s==PIN_SLOT)return validPin(v)?v:DEFAULTS[s];   // any 4 to 8 digits (the configurator may set one outside the menu's list)
            if(s==4||s==5||s>=8)return known(OPTIONS[s],v)?v:DEFAULTS[s];
            for(int i=0;i<v.length();i++)if(v.charAt(i)<'0'||v.charAt(i)>'9')return DEFAULTS[s];
            if(v.length()==0||v.length()>9)return DEFAULTS[s];
            long n=Long.parseLong(v);
            if(s==6&&(n<20L||n>500L)||s==7&&n>6L)return DEFAULTS[s];
            return String.valueOf(n);
        }catch(Throwable t){
            return DEFAULTS[s];
        }
    }
    /** 4 to 8 digits, leading zeros allowed. */
    static boolean validPin(String v){
        if(v==null||v.length()<4||v.length()>8)return false;
        for(int i=0;i<v.length();i++)if(v.charAt(i)<'0'||v.charAt(i)>'9')return false;
        return true;
    }
    private static boolean known(String[] list,String v){
        for(int i=0;i<list.length;i++)if(list[i].equals(v))return true;
        return false;
    }
    /** Value of "key=" in a MIBR_OPTIONS/1 text, or null. */
    static String lineValue(String text,String key){
        if(text==null||!text.startsWith("MIBR_OPTIONS/1"))return null;
        int pos=text.indexOf('\n');
        while(pos>=0&&pos<text.length()){
            int end=text.indexOf('\n',pos+1);
            if(end<0)end=text.length();
            String line=text.substring(pos+1,end).trim();
            pos=end<text.length()?end:-1;
            if(line.startsWith(key+"="))return line.substring(key.length()+1).trim();
        }
        return null;
    }

    /** The options.conf text with key=value set: other lines kept, crc32 line recomputed ("MIBR_OPTIONS/1" base when nothing usable). */
    static String build(String base,String key,String value){
        StringBuffer b=new StringBuffer();
        boolean done=false;
        if(base==null||!(base.startsWith("MIBR_OPTIONS/1\n")||base.startsWith("MIBR_OPTIONS/1\r\n")))base="MIBR_OPTIONS/1\nversion=1\n";
        int pos=0;
        while(pos<base.length()){
            int end=base.indexOf('\n',pos);
            if(end<0)end=base.length();
            String line=base.substring(pos,end);
            if(line.endsWith("\r"))line=line.substring(0,line.length()-1);
            pos=end+1;
            if(line.length()==0||line.startsWith("crc32="))continue;
            if(line.startsWith(key+"=")){
                if(!done)b.append(key).append('=').append(value).append('\n');
                done=true;
                continue;
            }
            b.append(line).append('\n');
        }
        if(!done)b.append(key).append('=').append(value).append('\n');
        String body=b.toString();
        CRC32 crc=new CRC32();
        try{crc.update(body.getBytes("UTF-8"));}catch(Throwable t){return null;}
        String hex=Long.toHexString(crc.getValue());
        while(hex.length()<8)hex="0"+hex;
        return body+"crc32="+hex+"\n";
    }

    /** Queue a new value for the supervisor. False when the wish is not one of the row's choices or the request cannot be written. */
    static boolean set(int key,String wish){
        int s=slot(key);
        if(s<0||wish==null||!known(OPTIONS[s],wish)||!available())return false;
        FileOutputStream out=null;
        try{
            String base=read(requestPath);
            if(base==null||!base.startsWith("MIBR_OPTIONS/1"))base=read(MibrTrafficStatus.optionsPath);
            String text=build(base,KEYS[s],wish);
            // registry "implies": switching the local Connect server on also switches the certificate check off (connect_nossl=on)
            if(text!=null&&key==MibrPopupEditorModel.CONNECT_SERVER&&"on".equals(wish))text=build(text,KEYS[MibrPopupEditorModel.CONNECT_NOSSL-MibrPopupEditorModel.NET_TR_INTERVAL],"on");
            if(text==null||text.length()>FILE_MAX)return false;
            // File.renameTo fails on the MMX /tmp (/dev/shmem has no rename): write the small request file in place in one write.
            // The supervisor accepts it only with a valid crc32 trailer, so a reader that sees a half-written file rejects it and retries.
            File req=new File(requestPath);
            if(req.exists())req.delete();
            out=new FileOutputStream(req);
            out.write(text.getBytes("UTF-8"));
            out.close();out=null;
            lastCrc=lineValue(text,"crc32");
            return true;
        }catch(Throwable t){
            return false;
        }finally{
            if(out!=null)try{out.close();}catch(Throwable ignored){}
        }
    }

    /** State of the last request written by this HMI: waiting in the queue, applied, rejected, SD write failed, or unknown (no ack). */
    static int ack(){
        if(lastCrc==null)return ACK_NONE;
        String queued=read(requestPath);
        if(queued!=null&&queued.startsWith("MIBR_OPTIONS/1"))return ACK_PENDING;
        String text=read(ackPath);
        if(text==null||!text.startsWith("MIBR_OPTIONS_ACK/1"))return ACK_NONE;
        if(!lastCrc.equals(ackLine(text,"request_crc")))return ACK_NONE;
        String r=ackLine(text,"result");
        if("OK".equals(r))return ACK_OK;
        if("REJECTED".equals(r))return ACK_REJECTED;
        if("SD_FAIL".equals(r))return ACK_SD_FAIL;
        return ACK_NONE;
    }
    private static String ackLine(String text,String key){
        int pos=text.indexOf('\n'+key+"=");
        if(pos<0)return null;
        int end=text.indexOf('\n',pos+1);
        if(end<0)end=text.length();
        return text.substring(pos+key.length()+2,end).trim();
    }
    /** Text behind the title of an options row: waiting, applied or a short error; empty when there is nothing to say. */
    static String ackSuffix(String id){
        if(!isRow(id))return "";
        switch(ack()){
            case ACK_PENDING:return " ("+MibrI18n.pick("wartet","pending")+")";
            case ACK_OK:return " ("+MibrI18n.pick("übernommen","applied")+")";
            case ACK_REJECTED:return " ("+MibrI18n.pick("abgelehnt","rejected")+")";
            case ACK_SD_FAIL:return " ("+MibrI18n.pick("SD-Karte nicht schreibbar","SD card not writable")+")";
            default:return "";
        }
    }

    private static String read(String path){
        FileInputStream in=null;
        try{
            File f=new File(path);
            long len=f.length();
            if(!f.isFile()||len<=0L||len>FILE_MAX)return null;
            byte[] b=new byte[(int)len];
            in=new FileInputStream(f);
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            return new String(b,0,n,"UTF-8");
        }catch(Throwable t){
            return null;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
    }
}
