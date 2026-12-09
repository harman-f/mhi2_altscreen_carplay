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
    /** Menu page of the module (registry `page`). Rows, sections and status sources come from the generated table, not from this class. */
    static final String PAGE="connect";
    static final String SOURCE_STATUS="/tmp/mibr-connect.status",SOURCE_RESTART="/tmp/mibr-connect.restart-needed";

    private static boolean onPage(int r){return r>=0&&PAGE.equals(MibrBlockTable.PAGE[r]);}
    /** Rows of the options kind on the page: stored in the traffic options file, written through MibrTrafficOptions. */
    static boolean isOptionsRow(String id){
        int r=MibrBlockTable.row(id);
        return onPage(r)&&MibrBlockTable.STORE[r].startsWith("options:");
    }
    /** Status rows of the page with a file source (the moved traffic rows keep their own status class). */
    static boolean isStatus(String id){
        int r=MibrBlockTable.row(id);
        return onPage(r)&&"status".equals(MibrBlockTable.BLOCK[r])&&MibrBlockTable.SOURCE[r].startsWith("file:")&&!MibrTrafficStatus.isRow(id);
    }
    /** Section header rows (hint) of the page: generated ids "connect.section.<section>". */
    static boolean isSection(String id){return id.startsWith(PAGE+".section.");}
    static boolean known(String id){
        return PAGE.equals(id)||isSection(id)||isOptionsRow(id)||isStatus(id);
    }
    static boolean installed(){return new File(markerPath).exists();}

    /** Rows of the page exist with the module; the options rows also need the telemetry options file. */
    static boolean available(String id){
        if(!installed())return false;
        if(isOptionsRow(id))return MibrTrafficOptions.available();
        return true;
    }

    /** Label key of an on/off value of an options row (generated table). */
    static String valueKey(String value){return "on".equals(value)?"common.on":"common.off";}

    /** Path of a registry source: the two module files can be reassigned by host tests. */
    private static String path(String p){
        if(SOURCE_STATUS.equals(p))return statusPath;
        if(SOURCE_RESTART.equals(p))return restartPath;
        return p;
    }

    /** Text behind a status row title (": <state text>"), empty for every other row. */
    static String suffix(String id){
        if(!isStatus(id))return "";
        int r=MibrBlockTable.row(id);
        String src=MibrBlockTable.SOURCE[r];
        int hash=src.indexOf('#');
        if(hash<0)return ": "+MibrStatusBlock.label(MibrStatusBlock.ERROR);
        String path=path(src.substring(5,hash)),key=src.substring(hash+1);
        File f=new File(path);
        String v=path.endsWith(".json")?readJson(path,key):read(path,key);
        if(v==null)return ": "+MibrI18n.t(id+".na");
        int stale=MibrBlockTable.STALE_AFTER_S[r];
        if(stale>0&&f.lastModified()>0L&&System.currentTimeMillis()-f.lastModified()>stale*1000L)return ": "+MibrStatusBlock.label(MibrStatusBlock.STALE);
        String text=MibrI18n.t(id+".st."+v);
        if(text.length()==0&&isCount(v))text=v;
        if(text.length()==0){
            MibrStatusBlock.rawToLog(id,v);
            return ": "+MibrStatusBlock.label(MibrStatusBlock.ERROR);
        }
        return ": "+text;
    }

    private static boolean isCount(String v){
        if(v.length()==0||v.length()>9)return false;
        for(int i=0;i<v.length();i++)if(v.charAt(i)<'0'||v.charAt(i)>'9')return false;
        return true;
    }

    /** Whole number of "key": N in a small JSON file (the counter files of the telemetry), or null. */
    private static String readJson(String path,String key){
        String text=readAll(path);
        if(text==null)return null;
        int pos=text.indexOf("\""+key+"\"");
        if(pos<0)return null;
        pos=text.indexOf(':',pos);
        if(pos<0)return null;
        pos++;
        while(pos<text.length()&&text.charAt(pos)==' ')pos++;
        int end=pos;
        while(end<text.length()&&text.charAt(end)>='0'&&text.charAt(end)<='9')end++;
        return end>pos?text.substring(pos,end):null;
    }

    private static String readAll(String path){
        FileInputStream in=null;
        try{
            File f=new File(path);
            if(!f.exists()||f.length()>4096L)return null;
            in=new FileInputStream(f);
            byte[] b=new byte[(int)f.length()];
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            return new String(b,0,n,"UTF-8");
        }catch(Throwable t){
            return null;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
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
