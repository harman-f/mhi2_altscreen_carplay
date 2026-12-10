package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/** Host test of the Connect page rows: module marker, options rows with implies, status words, mirror ids. Java 1.2 syntax. */
public final class MibrConnectMenuTest {
    private static int checks;
    private static void check(boolean ok,String what){
        checks++;
        if(!ok)throw new IllegalStateException("MIBR_CONNECT_MENU_FAIL "+what);
    }
    private static void write(File f,String text)throws Exception{
        f.getParentFile().mkdirs();
        FileOutputStream o=new FileOutputStream(f);
        o.write(text.getBytes("UTF-8"));
        o.close();
    }
    private static String read(File f)throws Exception{
        java.io.FileInputStream in=new java.io.FileInputStream(f);
        byte[] b=new byte[(int)f.length()];
        int n=0,k;
        while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
        in.close();
        return new String(b,0,n,"UTF-8");
    }
    public static void main(String[] args)throws Exception{
        File base=new File(System.getProperty("java.io.tmpdir"),"mibr-connect-test-"+System.currentTimeMillis());
        base.mkdirs();
        MibrI18n.forced="de_DE";
        File opt=new File(base,"mibr-config/options.conf"),req=new File(base,"req/options.new"),marker=new File(base,"connect.installed");
        File status=new File(base,"connect.status"),restart=new File(base,"connect.restart");
        MibrTrafficStatus.optionsPath=opt.getPath();
        MibrTrafficOptions.requestPath=req.getPath();
        MibrConnectMenu.markerPath=marker.getPath();
        MibrConnectMenu.statusPath=status.getPath();
        MibrConnectMenu.restartPath=restart.getPath();
        req.getParentFile().mkdirs();
        MibrTrafficOptions.availableOverride=1;

        int S=MibrPopupEditorModel.CONNECT_SERVER,H=MibrPopupEditorModel.CONNECT_HOSTS,N=MibrPopupEditorModel.CONNECT_NOSSL,W=MibrPopupEditorModel.CONNECT_WIZARD;
        check(MibrMenuFunctions.key("connect.local_server")==S&&MibrMenuFunctions.key("connect.hosts_redirect")==H
              &&MibrMenuFunctions.key("connect.nossl")==N&&MibrMenuFunctions.key("connect.wizard_filter")==W,"ids map to the virtual keys");
        check(MibrMenuFunctions.key("navi.quick")==MibrPopupEditorModel.NAVI_QUICK&&MibrPopupEditorModel.durable(MibrPopupEditorModel.NAVI_QUICK)==MibrDurableSwitch.NAVI_QUICK,"navi.quick is a durable switch");
        check(MibrTrafficOptions.slot(S)==8&&MibrTrafficOptions.slot(W)==11&&MibrTrafficOptions.slot(MibrPopupEditorModel.NET_TR_INCIDENTS)==7,"slots contiguous");
        for(int k=S;k<=W;k++){
            check("off".equals(MibrTrafficOptions.defaultValue(k))&&MibrTrafficOptions.options(k).length==2,"on/off row "+k);
            check(MibrPopupEditorModel.isVirtual(k),"virtual "+k);
        }
        check("Ein".equals(new MibrDraftChoiceModel(S).labelFor("on"))&&"Aus".equals(new MibrDraftChoiceModel(S).labelFor("off")),"labels");

        // availability follows the module marker
        check(!MibrMenuFunctions.available("connect.local_server")&&!MibrMenuFunctions.available("connect.status.server"),"hidden without the module");
        write(marker,"x");
        check(MibrMenuFunctions.available("connect.local_server")&&MibrMenuFunctions.available("connect.status.server")&&MibrMenuFunctions.available("traffic.live"),"offered with the module");
        MibrTrafficOptions.availableOverride=0;
        check(!MibrMenuFunctions.available("connect.local_server")&&MibrMenuFunctions.available("connect.status.server"),"options rows need the options applier");
        MibrTrafficOptions.availableOverride=1;

        // implies: server on also writes connect_nossl=on
        check(MibrTrafficOptions.set(S,"on")&&req.exists(),"set server on");
        String t=read(req);
        check(t.indexOf("telemetry_connect_server=on\n")>0&&t.indexOf("connect_nossl=on\n")>0&&t.indexOf("crc32=")>0,"implies written");
        check("on".equals(MibrTrafficOptions.value(S))&&"on".equals(MibrTrafficOptions.value(N)),"values shown");
        check(MibrTrafficOptions.set(S,"off"),"server off");
        t=read(req);
        check(t.indexOf("telemetry_connect_server=off\n")>0&&t.indexOf("connect_nossl=on\n")>0,"off leaves nossl untouched");
        check(!MibrTrafficOptions.set(H,"maybe"),"junk refused");

        // status words
        check((": "+MibrI18n.t("connect.status.server.na")).equals(MibrConnectMenu.suffix("connect.status.server")),"no status file: n/a text");
        write(status,"server=on\nregistration=none\nerror=zzz\n");
        check((": "+MibrI18n.t("connect.status.server.st.on")).equals(MibrConnectMenu.suffix("connect.status.server")),"known word");
        check(MibrConnectMenu.suffix("connect.status.error").equals(": "+MibrStatusBlock.label(MibrStatusBlock.ERROR)),"unknown word is the neutral error");
        check("".equals(MibrConnectMenu.suffix("traffic.interval")),"other rows: no suffix");
        status.setLastModified(System.currentTimeMillis()-MibrConnectMenu.STALE_MS-60000L);
        check(MibrConnectMenu.suffix("connect.status.server").equals(": "+MibrStatusBlock.label(MibrStatusBlock.STALE)),"old file is stale");
        /* registry 4d1f929e6: rows come from the generated table (sections, diagnostics, counters from a json file); traffic rows keep their own class */
        check(MibrConnectMenu.known("connect.section.kontingente")&&MibrConnectMenu.known("diag.here")&&MibrConnectMenu.known("quota.fuel.today"),"section, diagnostic and counter rows are the page's");
        check(!MibrConnectMenu.known("traffic.today")&&MibrTrafficStatus.isRow("traffic.today")&&"connect".equals(MibrBlockTable.PAGE[MibrBlockTable.row("traffic.today")]),"traffic.today: on the Connect page, still the traffic status row");
        status.setLastModified(System.currentTimeMillis());
        write(status,"here=ok\nfuel=err\nrestart=no\n");
        check((": "+MibrI18n.t("diag.here.st.ok")).equals(MibrConnectMenu.suffix("diag.here"))&&(": "+MibrI18n.t("diag.fuel.st.err")).equals(MibrConnectMenu.suffix("diag.fuel")),"diagnostic rows map their words");
        check((": "+MibrI18n.t("diag.restart_needed.st.no")).equals(MibrConnectMenu.suffix("diag.restart_needed")),"restart word from the status file");
        check((": "+MibrI18n.t("diag.google.na")).equals(MibrConnectMenu.suffix("diag.google")),"missing key: not available");
        check((": "+MibrI18n.t("quota.fuel.today.na")).equals(MibrConnectMenu.suffix("quota.fuel.today")),"missing counter file: not available");
        System.out.println("MIBR_CONNECT_MENU_OK checks="+checks);
    }
}
