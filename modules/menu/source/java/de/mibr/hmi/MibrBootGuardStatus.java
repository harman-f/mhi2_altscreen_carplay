package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * Read-only view of the boot guard (state/boot/disabled, boot-count, last-trip, written by boot-guard.ksh) for the
 * Diagnose page. Nothing is written here: the reset goes through the broker (BOOTGUARD_RESET).
 */
final class MibrBootGuardStatus {
    private static final int LIMIT=6;
    /** Host tests point this at a temporary directory. */
    static String dir="/mnt/app/root/mibr/state/boot";
    private static String message;
    private MibrBootGuardStatus(){}

    static synchronized String message(){return message;}
    static synchronized void message(String text){message=text;}

    /** The action row of the Diagnose page: title plus the outcome of the last tap. */
    static String resetRowLabel(){
        String text=MibrI18n.pick("Notschalter zurücksetzen","Reset kill switch");
        String m=message();
        return m==null?text:text+": "+m;
    }

    static String statusLine(){
        String head=MibrI18n.pick("Notschalter: ","Kill switch: ");
        try{
            StringBuffer out=new StringBuffer(head);
            File disabled=new File(dir,"disabled");
            if(disabled.exists()){
                String reason=read(disabled);
                if(reason!=null&&reason.startsWith("auto:"))
                    out.append(MibrI18n.pick("AUSGELÖST (automatisch) – Probestart läuft","TRIPPED (automatic) – probe boot running"));
                else
                    out.append(MibrI18n.pick("AUSGELÖST (manuell)","TRIPPED (manual)"));
            }else{
                out.append(MibrI18n.pick("aus (Fehlstarts ","off (failed starts ")).append(count()).append('/').append(LIMIT).append(')');
            }
            if(new File(dir,"last-trip").exists())
                out.append(MibrI18n.pick("; zuletzt ausgelöst, selbst geheilt","; last tripped, healed itself"));
            return out.toString();
        }catch(Throwable t){
            return head+MibrI18n.pick("unbekannt","unknown");
        }
    }

    /** Like the script: a missing or malformed counter is 0. */
    private static int count(){
        String text=read(new File(dir,"boot-count"));
        if(text==null)return 0;
        text=text.trim();
        if(text.length()==0||text.length()>4)return 0;
        int n=0;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c<'0'||c>'9')return 0;
            n=n*10+(c-'0');
        }
        return n;
    }

    /** First line of a file of at most 512 bytes, or null (missing, empty, too large, unreadable). */
    private static String read(File f){
        long length=f.length();
        if(length<=0L||length>512L)return null;
        FileInputStream in=null;
        try{
            byte[] b=new byte[(int)length];
            in=new FileInputStream(f);
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            String text=new String(b,0,n,"US-ASCII");
            int nl=text.indexOf('\n');
            return nl<0?text:text.substring(0,nl);
        }catch(Throwable t){
            return null;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
    }
}
