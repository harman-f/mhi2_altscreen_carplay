package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Vector;

/** Host test of the generated block table against the hand-written rows, the status states, the language path and the options ack. Java 1.2 syntax. */
public final class MibrMenuBlocksTest {
    private static int checks;
    private static void check(boolean ok,String what){
        checks++;
        if(!ok)throw new IllegalStateException("MIBR_MENU_BLOCKS_FAIL "+what);
    }
    private static void write(File f,String text)throws Exception{
        f.getParentFile().mkdirs();
        FileOutputStream o=new FileOutputStream(f);
        o.write(text.getBytes("UTF-8"));
        o.close();
    }
    private static String join(String[] a){
        StringBuffer b=new StringBuffer();
        for(int i=0;i<a.length;i++){if(i>0)b.append('|');b.append(a[i]);}
        return b.toString();
    }

    private static Vector only(Vector log,String prefix){
        Vector v=new Vector();
        for(int i=0;i<log.size();i++)if(log.elementAt(i).toString().startsWith(prefix))v.addElement(log.elementAt(i));
        return v;
    }

    public static void main(String[] args)throws Exception{
        /* 1. switches: the generated table equals MibrDurableSwitch.ALL (file, magic, verb, capability, values, default) */
        check(MibrBlockTable.SW_ID.length==MibrDurableSwitch.ALL.length+1&&MibrBlockTable.sw("wireless_hookmode")>=0&&MibrBlockTable.sw("popup_internet")>=0,"switch count "+MibrBlockTable.SW_ID.length+" vs "+MibrDurableSwitch.ALL.length);
        for(int i=0;i<MibrDurableSwitch.ALL.length;i++){
            MibrDurableSwitch s=MibrDurableSwitch.ALL[i];
            int k=MibrBlockTable.sw(s.capability);
            check(k>=0,"switch in table "+s.capability);
            check(MibrBlockTable.SW_VERB[k].equals(s.verb),"verb "+s.capability);
            check(MibrBlockTable.SW_FILE[k].equals(s.file),"file "+s.capability+" "+s.file+" vs "+MibrBlockTable.SW_FILE[k]);
            check(MibrBlockTable.SW_DEFAULT[k].equals(s.defaultValue()),"default "+s.capability);
            if(s.values!=null){
                String[] t=MibrBlockTable.SW_VALUES[k].split("\\|");
                check(t.length==s.values.length,"value count "+s.capability);
                for(int j=0;j<t.length;j++){
                    boolean found=false;
                    for(int q=0;q<s.values.length;q++)if(s.values[q].equals(t[j]))found=true;
                    check(found,"value "+t[j]+" of "+s.capability);
                }
            }else check(MibrBlockTable.SW_VALUES[k].length()==0,"rect "+s.capability);
        }
        /* 2. rows: every block row of the table has a function in this build, with the same switch, default, values and labels */
        MibrI18n.forced="de_DE";
        int rows=0;
        for(int r=0;r<MibrBlockTable.IDS.length;r++){
            String id=MibrBlockTable.IDS[r];
            String store=MibrBlockTable.STORE[r];
            if(MibrBlockTable.CONFIGURATOR_ONLY[r])continue;
            if("status".equals(MibrBlockTable.BLOCK[r])){check(MibrWirelessMenu.available(id)||MibrTrafficStatus.isRow(id)||id.startsWith("wireless."),"status row known: "+id);continue;}
            int key=MibrMenuFunctions.key(id);
            check(key>=0,"row has a function: "+id);
            rows++;
            if("cas".equals(store)){
                MibrDurableSwitch d=MibrPopupEditorModel.durable(key);
                check(d!=null,"durable behind "+id);
                check(d.capability.equals(MibrBlockTable.TARGET[r]),"switch of "+id);
                String block=MibrBlockTable.BLOCK[r];
                if("dropdown".equals(block)&&MibrBlockTable.VALUES[r].length()>0){
                    String[] want=MibrBlockTable.VALUES[r].split("\\|");
                    String[] de=MibrBlockTable.VALUES_DE[r].split("\\|");
                    String[] en=MibrBlockTable.VALUES_EN[r].split("\\|");
                    MibrDraftChoiceModel m=new MibrDraftChoiceModel(key);
                    String[] have=m.options();
                    check(have.length==want.length,"option count "+id);
                    for(int i=0;i<want.length;i++){
                        check(have[i].equals(want[i]),"option order "+id+" "+want[i]);
                        MibrI18n.forced="de_DE";
                        check(m.labelFor(want[i]).equals(de[i]),"de label "+id+" "+want[i]+": "+m.labelFor(want[i])+" vs "+de[i]);
                        MibrI18n.forced="en_US";
                        check(m.labelFor(want[i]).equals(en[i]),"en label "+id+" "+want[i]+": "+m.labelFor(want[i])+" vs "+en[i]);
                    }
                    MibrI18n.forced="de_DE";
                }
                if(MibrBlockTable.DEFAULT[r].length()>0)check(MibrBlockTable.DEFAULT[r].equals(d.defaultValue()),"default of "+id);
            }else if(store.startsWith("options:")){
                int slot=MibrTrafficOptions.slot(key);
                check(slot>=0,"options slot "+id);
                check(MibrTrafficOptions.KEYS[slot].equals(store.substring(8)),"options key "+id);
                check(MibrTrafficOptions.DEFAULTS[slot].equals(MibrBlockTable.DEFAULT[r]),"options default "+id);
                if(MibrBlockTable.VALUES[r].length()==0){
                    /* toggle row on an options key (Connect page): on|off, labels from the common table */
                    check(join(MibrTrafficOptions.OPTIONS[slot]).equals("on|off"),"options toggle values "+id);
                    continue;
                }
                String[] want=MibrBlockTable.VALUES[r].split("\\|");
                check(join(MibrTrafficOptions.OPTIONS[slot]).equals(join(want)),"options values "+id);
                String[] de=MibrBlockTable.VALUES_DE[r].split("\\|");
                String[] en=MibrBlockTable.VALUES_EN[r].split("\\|");
                MibrDraftChoiceModel m=new MibrDraftChoiceModel(key);
                for(int i=0;i<want.length;i++){
                    MibrI18n.forced="de_DE";
                    check(m.labelFor(want[i]).equals(de[i]),"de label "+id+" "+want[i]+": "+m.labelFor(want[i])+" vs "+de[i]);
                    MibrI18n.forced="en_US";
                    check(m.labelFor(want[i]).equals(en[i]),"en label "+id+" "+want[i]+": "+m.labelFor(want[i])+" vs "+en[i]);
                }
                MibrI18n.forced="de_DE";
            }
        }
        check(rows>=50,"enough rows checked: "+rows);
        /* every catalog row of the unit has a generated label, and the i18n table has no empty text */
        for(int i=0;i<MibrMenuCatalog.IDS.length;i++){
            int at=-1;
            for(int k=0;k<MibrI18nTable.KEYS.length;k++)if(MibrI18nTable.KEYS[k].equals(MibrMenuCatalog.IDS[i]))at=k;
            check(at>=0,"i18n key of catalog row "+MibrMenuCatalog.IDS[i]);
            check(MibrI18nTable.DE[at].equals(MibrMenuCatalog.DE[i])&&MibrI18nTable.EN[at].equals(MibrMenuCatalog.EN[i]),"i18n text "+MibrMenuCatalog.IDS[i]);
        }
        for(int k=0;k<MibrI18nTable.KEYS.length;k++)check(MibrI18nTable.DE[k].length()>0&&MibrI18nTable.EN[k].length()>0,"i18n complete "+MibrI18nTable.KEYS[k]);
        check("Ein".equals(MibrI18n.t("common.on")),"t() de");
        MibrI18n.forced="en_US";
        check("On".equals(MibrI18n.t("common.on")),"t() en");
        MibrI18n.forced="de_DE";
        check("".equals(MibrI18n.t("no.such.key")),"missing key shows nothing");
        /* options defaults and bounds of the table equal TrafficStatus limits */
        int wr=MibrBlockTable.row("wireless.status");
        check(wr>=0&&MibrBlockTable.STALE_AFTER_S[wr]*1000L==MibrWirelessStatus.STALE_MS,"wireless status stale time");

        /* 3. status states */
        check(MibrStatusBlock.state(false,false,0L,20)==MibrStatusBlock.NA,"no source = NA");
        check(MibrStatusBlock.state(true,false,0L,20)==MibrStatusBlock.ERROR,"unparsed = ERROR");
        check(MibrStatusBlock.state(true,true,21000L,20)==MibrStatusBlock.STALE,"old = STALE");
        check(MibrStatusBlock.state(true,true,19000L,20)==MibrStatusBlock.OK,"fresh = OK");
        check(MibrStatusBlock.state(true,true,99999999L,0)==MibrStatusBlock.OK,"stale_after 0 never stale");
        final Vector log=new Vector();
        MibrSafeArea.diag=new MibrSafeArea.Diag(){public void line(String t){log.addElement(t);}};
        String a=MibrStatusBlock.serviceError("WIRELESS_USB_GET","BROKER_REFUSED_17");
        String b=MibrStatusBlock.parseError("WIRELESS_USB_GET","bad frame");
        check(a.equals(b)&&"Status nicht verfügbar".equals(a),"same short text for service and parse error: "+a);
        check(a.indexOf("BROKER")<0&&b.indexOf("frame")<0,"no raw code on the screen");
        check(only(log,"MIBR_STATUS").size()==2&&only(log,"MIBR_STATUS").elementAt(0).toString().indexOf("MIBR_STATUS_SERVICE_ERROR")==0&&only(log,"MIBR_STATUS").elementAt(0).toString().indexOf("BROKER_REFUSED_17")>0,"service error logged");
        check(only(log,"MIBR_STATUS").elementAt(1).toString().indexOf("MIBR_STATUS_PARSE_ERROR")==0,"parse error has its own code");
        log.removeAllElements();
        File st=new File(System.getProperty("java.io.tmpdir"),"mibr-blocks-test-"+System.currentTimeMillis()+"/wireless.status");
        write(st,"state=error\nlast_error=iap2_timeout_17\n");
        MibrWirelessStatus.path=st.getPath();
        MibrWirelessStatus.featuresDir=st.getParent();
        write(new File(st.getParent(),MibrWirelessStatus.markerName),"1");
        MibrWirelessStatus.Info info=MibrWirelessStatus.read();
        String text=MibrWirelessStatus.text(true,info);
        check("Fehler".equals(text),"error shown without code: "+text);
        check(only(log,"MIBR_STATUS").size()==1&&only(log,"MIBR_STATUS").elementAt(0).toString().indexOf("iap2_timeout_17")>0,"error code only in the log");
        MibrWirelessStatus.text(true,info);
        check(only(log,"MIBR_STATUS").size()==1,"raw code is logged once, not on every render");
        check(MibrWirelessStatus.state(info)==MibrStatusBlock.ERROR,"wireless four-state");
        MibrWirelessStatus.path=st.getPath()+".none";
        check(MibrWirelessStatus.state(MibrWirelessStatus.read())==MibrStatusBlock.NA,"wireless NA");

        /* 4. language: path logging and the Skoda fallback */
        log.removeAllElements();
        MibrI18n.forced=null;
        MibrI18n.skodaFallback=false;
        check(!MibrI18n.german(),"unreadable language without profile fallback = English");
        check(!MibrI18n.german(),"again");
        check(only(log,"MIBR_LANG").size()==1&&only(log,"MIBR_LANG").elementAt(0).toString().startsWith("MIBR_LANG path=service-absent tag=- result=en"),"path logged once: "+log);
        MibrI18n.profile("skoda-mu1440-p4526");
        check(MibrI18n.skodaFallback,"Skoda profile sets the fallback");
        check(MibrI18n.german(),"unreadable language on Skoda MU1440 = German");
        check(only(log,"MIBR_LANG").size()==2&&only(log,"MIBR_LANG").elementAt(1).toString().indexOf("result=de fallback=skoda-de")>0,"fallback logged: "+log);
        MibrI18n.forced="cs_CZ";
        check(!MibrI18n.german(),"a readable non-German language stays English on Skoda");
        MibrI18n.forced="";
        check(MibrI18n.german(),"empty tag counts as unreadable");
        MibrI18n.forced="en_GB";
        MibrI18n.applyMenuOverride("de");
        check(MibrI18n.german(),"German override wins");
        MibrI18n.applyMenuOverride("en");
        MibrI18n.forced=null;
        check(!MibrI18n.german(),"English override wins over the fallback");
        MibrI18n.applyMenuOverride("AUTO");
        MibrI18n.profile("seat-mu1409-p4708");
        check(!MibrI18n.skodaFallback&&!MibrI18n.german(),"SEAT profile keeps English");
        MibrI18n.forced="de_DE";
        MibrSafeArea.diag=null;

        /* 5. options ack */
        File base=new File(System.getProperty("java.io.tmpdir"),"mibr-blocks-ack-"+System.currentTimeMillis());
        MibrTrafficStatus.optionsPath=new File(base,"mibr-config/options.conf").getPath();
        MibrTrafficOptions.requestPath=new File(base,"req/options.new").getPath();
        MibrTrafficOptions.ackPath=new File(base,"mibr-options.ack").getPath();
        new File(base,"req").mkdirs();
        MibrTrafficOptions.availableOverride=1;
        int D=MibrPopupEditorModel.NET_TR_DAILY;
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_NONE&&"".equals(MibrTrafficOptions.ackSuffix("traffic.daily")),"nothing before the first change");
        check(MibrTrafficOptions.set(D,"200"),"set");
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_PENDING&&" (wartet)".equals(MibrTrafficOptions.ackSuffix("traffic.daily")),"queued = pending");
        String crc=MibrTrafficOptions.lineValue(read(MibrTrafficOptions.requestPath),"crc32");
        new File(MibrTrafficOptions.requestPath).delete();
        write(new File(MibrTrafficOptions.ackPath),"MIBR_OPTIONS_ACK/1\ngeneration=1\nresult=OK\nrequest_crc="+crc+"\nkeys=telemetry_traffic_daily\n");
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_OK&&" (übernommen)".equals(MibrTrafficOptions.ackSuffix("traffic.daily")),"applied");
        check("".equals(MibrTrafficOptions.ackSuffix("telemetry.traffic")),"other rows show no ack");
        write(new File(MibrTrafficOptions.ackPath),"MIBR_OPTIONS_ACK/1\ngeneration=2\nresult=REJECTED\nrequest_crc="+crc+"\nbad=x\n");
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_REJECTED,"rejected");
        write(new File(MibrTrafficOptions.ackPath),"MIBR_OPTIONS_ACK/1\ngeneration=3\nresult=SD_FAIL\nrequest_crc="+crc+"\n");
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_SD_FAIL,"sd fail");
        write(new File(MibrTrafficOptions.ackPath),"MIBR_OPTIONS_ACK/1\ngeneration=4\nresult=OK\nrequest_crc=00000000\n");
        check(MibrTrafficOptions.ack()==MibrTrafficOptions.ACK_NONE,"an ack of another request is not ours");
        System.out.println("MIBR_MENU_BLOCKS_TEST_PASS checks="+checks+" rows="+rows);
    }
    private static String read(String path)throws Exception{
        java.io.FileInputStream in=new java.io.FileInputStream(path);
        byte[] b=new byte[(int)new File(path).length()];
        int n=0,k;
        while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
        in.close();
        return new String(b,0,n,"UTF-8");
    }
}
