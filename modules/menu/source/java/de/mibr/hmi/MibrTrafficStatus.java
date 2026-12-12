package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

/**
 * Live traffic (HERE) usage on the Netzwerk page: "Heute: N / M", "Diesen Monat: N / M" and the pause reason. Read only.
 *
 * Sources (all on the SD card, written by the telemetry service mibmqtt, never by the HMI):
 *  - state/traffic-counter.json  {"v":1,"day":"YYYY-MM-DD","day_n":..,"month":"YYYY-MM","month_n":..}, UTC dates; a counter of an
 *    earlier day / month counts as 0 for today / this month (mibmqtt rolls it at its next request).
 *  - the limits M: options.conf (MIBR_OPTIONS/1) keys telemetry_traffic_daily (10..500, default 400) and telemetry_traffic_monthly
 *    (100..2500, default 2400), clamped like the service does; a value that is not a plain number is ignored (default).
 *  - the pause reason: the service publishes traffic_paused_reason (none, daily, monthly, auth, ratelimit, volume, nokey, clock,
 *    state, off) and keeps it in logs/status.json "last_values"; without that value the reason is derived from the counters.
 * The rows exist only while the telemetry directory is on the SD card. Everything is bounded and swallows its errors.
 */
final class MibrTrafficStatus {
    /** Host tests point these at temporary files. */
    static String dir="/fs/sda0/mib-telemetry";
    static String counterPath="/fs/sda0/mib-telemetry/state/traffic-counter.json";
    static String statusPath="/fs/sda0/mib-telemetry/logs/status.json";
    static String optionsPath="/fs/sda0/mibr-config/options.conf";
    /** Host tests: fixed time in ms, else the unit clock. */
    static long nowMs=-1L;
    static final int DAILY_DEFAULT=400,DAILY_MIN=10,DAILY_MAX=500,MONTHLY_DEFAULT=2400,MONTHLY_MIN=100,MONTHLY_MAX=2500;
    private static final int FILE_MAX=65536;

    private MibrTrafficStatus(){}

    static boolean isRow(String id){
        return "traffic.today".equals(id)||"traffic.month".equals(id)||"traffic.pause".equals(id);
    }
    /** The usage rows exist while the telemetry service directory is on the SD card. */
    static boolean dirExists(){return new File(dir).isDirectory();}
    static boolean available(String id){
        return isRow(id)&&new File(dir).isDirectory();
    }

    /** Parsed counter file; null when missing or not the exact v1 shape. */
    static final class Counter {
        final String day,month;
        final int dayN,monthN;
        Counter(String day,String month,int dayN,int monthN){this.day=day;this.month=month;this.dayN=dayN;this.monthN=monthN;}
    }

    static Counter parseCounter(String text){
        if(text==null)return null;
        try{
            if(number(text,"v")!=1L)return null;
            String day=string(text,"day"),month=string(text,"month");
            long dayN=number(text,"day_n"),monthN=number(text,"month_n");
            if(day==null||month==null||day.length()!=10||month.length()!=7||!day.startsWith(month))return null;
            if(dayN<0L||monthN<0L||dayN>100000000L||monthN>100000000L)return null;
            return new Counter(day,month,(int)dayN,(int)monthN);
        }catch(Throwable t){
            return null;
        }
    }
    /** Value of a "key":"text" pair, or null. */
    static String string(String json,String key){
        int v=valueStart(json,key);
        if(v<0||v>=json.length()||json.charAt(v)!='"')return null;
        int end=json.indexOf('"',v+1);
        if(end<0)return null;
        return json.substring(v+1,end);
    }
    /** Value of a "key":123 pair, or -1 (also for anything that is not a plain non-negative integer). */
    static long number(String json,String key){
        int v=valueStart(json,key);
        if(v<0)return -1L;
        int e=v;
        while(e<json.length()&&json.charAt(e)>='0'&&json.charAt(e)<='9')e++;
        if(e==v||e-v>9)return -1L;
        return Long.parseLong(json.substring(v,e));
    }
    /** Index of the first character of the value behind "key" and the colon (blanks skipped), or -1. */
    private static int valueStart(String json,String key){
        String k="\""+key+"\"";
        int p=json.indexOf(k);
        if(p<0)return -1;
        p+=k.length();
        while(p<json.length()&&(json.charAt(p)==' '||json.charAt(p)=='\t'||json.charAt(p)=='\r'||json.charAt(p)=='\n'))p++;
        if(p>=json.length()||json.charAt(p)!=':')return -1;
        p++;
        while(p<json.length()&&(json.charAt(p)==' '||json.charAt(p)=='\t'||json.charAt(p)=='\r'||json.charAt(p)=='\n'))p++;
        return p;
    }

    /** options.conf (first line MIBR_OPTIONS/1) value of key, clamped to lo..hi, or the default for a missing / non-numeric value. */
    static int limit(String options,String key,int def,int lo,int hi){
        if(options==null||!options.startsWith("MIBR_OPTIONS/1"))return def;
        int pos=options.indexOf('\n');
        while(pos>=0&&pos<options.length()){
            int end=options.indexOf('\n',pos+1);
            if(end<0)end=options.length();
            String line=options.substring(pos+1,end).trim();
            pos=end<options.length()?end:-1;
            if(!line.startsWith(key+"="))continue;
            String v=line.substring(key.length()+1).trim();
            if(v.length()==0||v.length()>9)return def;
            for(int i=0;i<v.length();i++)if(v.charAt(i)<'0'||v.charAt(i)>'9')return def;
            long n=Long.parseLong(v);
            return n<lo?lo:n>hi?hi:(int)n;
        }
        return def;
    }

    /** UTC date "YYYY-MM-DD" of a time in ms. */
    static String utcDate(long ms){
        Calendar c=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTime(new Date(ms));
        return pad(c.get(Calendar.YEAR),4)+"-"+pad(c.get(Calendar.MONTH)+1,2)+"-"+pad(c.get(Calendar.DAY_OF_MONTH),2);
    }
    private static String pad(int v,int n){
        String s=String.valueOf(v);
        while(s.length()<n)s="0"+s;
        return s;
    }
    private static long now(){return nowMs>=0L?nowMs:System.currentTimeMillis();}

    /** Requests of today (UTC) from the stored counter; -1 when there is no counter. A clock before 2026 does not roll the counter. */
    static int today(Counter c,String utcToday){
        if(c==null)return -1;
        return utcToday.compareTo("2026")>=0&&utcToday.compareTo(c.day)>0?0:c.dayN;
    }
    static int month(Counter c,String utcToday){
        if(c==null)return -1;
        return utcToday.compareTo("2026")>=0&&utcToday.substring(0,7).compareTo(c.month)>0?0:c.monthN;
    }

    /** Text appended to the title of a usage row ("" for any other row). */
    static String suffix(String id){
        if(!isRow(id))return "";
        try{
            if("traffic.pause".equals(id))return ": "+pauseText();
            Counter c=parseCounter(read(counterPath));
            String options=read(optionsPath);
            String d=utcDate(now());
            if("traffic.today".equals(id)){
                int m=limit(options,"telemetry_traffic_daily",DAILY_DEFAULT,DAILY_MIN,DAILY_MAX);
                return ": "+(c==null?"0":String.valueOf(today(c,d)))+" / "+m;
            }
            int m=limit(options,"telemetry_traffic_monthly",MONTHLY_DEFAULT,MONTHLY_MIN,MONTHLY_MAX);
            return ": "+(c==null?"0":String.valueOf(month(c,d)))+" / "+m;
        }catch(Throwable t){
            return ": ?";
        }
    }

    /** Pause reason in words. */
    static String pauseText(){
        return pauseText(MibrDurableSwitch.TELEMETRY_TRAFFIC.persistedValue(),MibrDurableSwitch.TELEMETRY.persistedValue());
    }
    /** Seams for the host test: the values of the traffic switch and of the telemetry switch. */
    static String pauseText(String trafficSwitch,String telemetrySwitch){
        if("off".equals(trafficSwitch))return MibrI18n.pick("aus (Schalter)","off (switch)");
        if("off".equals(telemetrySwitch))return MibrI18n.pick("Telemetrie aus","telemetry off");
        String status=read(statusPath);
        String reason=status==null?null:string(status,"traffic_paused_reason");
        if(reason==null||reason.length()==0){
            Counter c=parseCounter(read(counterPath));
            String options=read(optionsPath),d=utcDate(now());
            if(c!=null&&today(c,d)>=limit(options,"telemetry_traffic_daily",DAILY_DEFAULT,DAILY_MIN,DAILY_MAX))reason="daily";
            else if(c!=null&&month(c,d)>=limit(options,"telemetry_traffic_monthly",MONTHLY_DEFAULT,MONTHLY_MIN,MONTHLY_MAX))reason="monthly";
            else reason="none";
        }
        return reasonText(reason);
    }
    static String reasonText(String r){
        if("none".equals(r))return MibrI18n.pick("keine","none");
        if("daily".equals(r))return MibrI18n.pick("Tageslimit erreicht","daily limit reached");
        if("monthly".equals(r))return MibrI18n.pick("Monatslimit erreicht","monthly limit reached");
        if("auth".equals(r))return MibrI18n.pick("Schlüssel abgelehnt","key rejected");
        if("ratelimit".equals(r))return MibrI18n.pick("HERE-Ratenlimit","HERE rate limit");
        if("volume".equals(r))return MibrI18n.pick("Tagesvolumen erreicht","daily volume reached");
        if("nokey".equals(r))return MibrI18n.pick("kein HERE-Schlüssel","no HERE key");
        if("clock".equals(r))return MibrI18n.pick("Uhr nicht gesetzt","clock not set");
        if("state".equals(r))return MibrI18n.pick("Zähler nicht schreibbar","counter not writable");
        if("off".equals(r))return MibrI18n.pick("aus","off");
        return MibrI18n.pick("unbekannt","unknown");
    }

    /** Whole small file as text, or null (missing, too large, unreadable). */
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
