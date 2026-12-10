package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.zip.CRC32;

/** Host test of the in-car traffic limit rows: choices, shown value, request file with options.conf lines and crc32. Java 1.2 syntax. */
public final class MibrTrafficOptionsTest {
    private static int checks;
    private static void check(boolean ok,String what){
        checks++;
        if(!ok)throw new IllegalStateException("MIBR_TRAFFIC_OPTIONS_FAIL "+what);
    }
    private static void write(File f,String text)throws Exception{
        f.getParentFile().mkdirs();
        FileOutputStream o=new FileOutputStream(f);
        o.write(text.getBytes("UTF-8"));
        o.close();
    }
    private static String read(File f)throws Exception{
        FileInputStream in=new FileInputStream(f);
        byte[] b=new byte[(int)f.length()];
        int n=0,k;
        while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
        in.close();
        return new String(b,0,n,"UTF-8");
    }
    /** crc32 line is valid: hex of the CRC over everything before it. */
    private static boolean crcOk(String text){
        int p=text.lastIndexOf("crc32=");
        if(p<0)return false;
        CRC32 c=new CRC32();
        try{c.update(text.substring(0,p).getBytes("UTF-8"));}catch(Exception e){return false;}
        String h=Long.toHexString(c.getValue());
        while(h.length()<8)h="0"+h;
        return text.substring(p).equals("crc32="+h+"\n");
    }

    public static void main(String[] args)throws Exception{
        File base=new File(System.getProperty("java.io.tmpdir"),"mibr-trafficopt-test-"+System.currentTimeMillis());
        base.mkdirs();
        MibrI18n.forced="de_DE";
        File opt=new File(base,"mibr-config/options.conf"),req=new File(base,"req/options.new");
        MibrTrafficStatus.optionsPath=opt.getPath();
        MibrTrafficOptions.requestPath=req.getPath();
        req.getParentFile().mkdirs();
        int I=MibrPopupEditorModel.NET_TR_INTERVAL,D=MibrPopupEditorModel.NET_TR_DAILY,M=MibrPopupEditorModel.NET_TR_MONTHLY,
            B=MibrPopupEditorModel.NET_TR_MB,P=MibrPopupEditorModel.NET_TR_PROFILE,
            F=MibrPopupEditorModel.NET_TR_FUEL,R=MibrPopupEditorModel.NET_TR_SVRADIUS,N=MibrPopupEditorModel.NET_TR_INCIDENTS;

        // rows, keys, choices
        check(MibrTrafficOptions.slot(I)==0&&MibrTrafficOptions.slot(P)==4&&MibrTrafficOptions.slot(F)==5&&MibrTrafficOptions.slot(R)==6&&MibrTrafficOptions.slot(N)==7&&MibrTrafficOptions.slot(MibrPopupEditorModel.CONNECT_WIZARD+1)==-1&&MibrTrafficOptions.slot(I-1)==-1,"slots");
        check(MibrMenuFunctions.key("traffic.interval")==I&&MibrMenuFunctions.key("traffic.daily")==D&&MibrMenuFunctions.key("traffic.monthly")==M
              &&MibrMenuFunctions.key("traffic.mb")==B&&MibrMenuFunctions.key("traffic.profile")==P,"catalog ids map to the virtual keys");
        check(MibrPopupEditorModel.isVirtual(P)&&MibrPopupEditorModel.durable(P)==null&&!new MibrPopupEditorModel().directToggle(P),"dropdown rows, no durable switch");
        MibrDraftChoiceModel dm=new MibrDraftChoiceModel(D);
        String[] opts=dm.options();
        check(opts.length==7&&"10".equals(opts[0])&&"400".equals(opts[5])&&"500".equals(opts[6]),"daily choices");
        check(MibrTrafficOptions.options(I)[1].equals("7")&&MibrTrafficOptions.options(M)[5].equals("2400")&&MibrTrafficOptions.options(B)[3].equals("30")
              &&MibrTrafficOptions.options(P).length==5,"default values are choices");
        for(int k=I;k<=N;k++){
            String[] o=MibrTrafficOptions.options(k);
            boolean hasDefault=false;
            for(int i=0;i<o.length;i++)if(o[i].equals(MibrTrafficOptions.defaultValue(k)))hasDefault=true;
            check(hasDefault,"default of row "+k+" is offered");
        }
        check("5 Min.".equals(new MibrDraftChoiceModel(I).labelFor("5"))&&"30 MB".equals(new MibrDraftChoiceModel(B).labelFor("30"))
              &&"400 Anfragen".equals(dm.labelFor("400"))&&"b (Standard)".equals(new MibrDraftChoiceModel(P).labelFor("b")),"labels");

        check(MibrMenuFunctions.key("fuel.type")==F&&MibrMenuFunctions.key("streetview.radius")==R&&MibrMenuFunctions.key("traffic.incidents")==N,"new catalog ids map to the virtual keys");
        check("E10".equals(new MibrDraftChoiceModel(F).labelFor("e10"))&&"E5".equals(new MibrDraftChoiceModel(F).labelFor("e5"))&&"Diesel".equals(new MibrDraftChoiceModel(F).labelFor("diesel"))
              &&"150 m".equals(new MibrDraftChoiceModel(R).labelFor("150"))&&"Aus".equals(new MibrDraftChoiceModel(N).labelFor("0"))&&"Jeder 3. Abruf".equals(new MibrDraftChoiceModel(N).labelFor("3")),"new labels");
        check("e10".equals(MibrTrafficOptions.defaultValue(F))&&"150".equals(MibrTrafficOptions.defaultValue(R))&&"3".equals(MibrTrafficOptions.defaultValue(N))
              &&"e10".equals(MibrTrafficOptions.value(F))&&"150".equals(MibrTrafficOptions.value(R))&&"3".equals(MibrTrafficOptions.value(N)),"new rows: defaults");
        check(MibrTrafficOptions.isRow("fuel.type")&&MibrTrafficOptions.isRow("streetview.radius")&&MibrTrafficOptions.isRow("traffic.incidents"),"new row ids");
        // fuel type and radius need the gate JAR as well as telemetry; incidents only telemetry
        String savedGate=MibrMenuFunctions.googleEarthGate;
        MibrMenuFunctions.googleEarthGate=new File(base,"no-gate.jar").getPath();
        MibrTrafficOptions.availableOverride=1;
        check(!MibrMenuFunctions.available("fuel.type")&&!MibrMenuFunctions.available("streetview.radius")&&MibrMenuFunctions.available("traffic.incidents"),"fuel/radius hidden without the gate JAR");
        File gate=new File(base,"gate.jar");write(gate,"x");
        MibrMenuFunctions.googleEarthGate=gate.getPath();
        check(MibrMenuFunctions.available("fuel.type")&&MibrMenuFunctions.available("streetview.radius"),"fuel/radius offered with the gate JAR");
        MibrTrafficOptions.availableOverride=0;
        check(!MibrMenuFunctions.available("fuel.type")&&!MibrMenuFunctions.available("traffic.incidents"),"all hidden while telemetry is off");
        MibrMenuFunctions.googleEarthGate=savedGate;

        // availability follows the telemetry switch and directory; gated otherwise
        MibrTrafficOptions.availableOverride=0;
        check(!MibrTrafficOptions.available()&&!MibrMenuFunctions.available("traffic.daily"),"rows hidden while telemetry is off");
        check(new MibrPopupEditorModel().liveViewGated(D),"gated while telemetry is off");
        check(!MibrTrafficOptions.set(D,"250")&&!req.exists(),"no request while unavailable");
        MibrTrafficOptions.availableOverride=1;
        check(MibrMenuFunctions.available("traffic.profile")&&!new MibrPopupEditorModel().liveViewGated(D),"rows offered while telemetry is on");

        // shown value: defaults, options.conf, junk
        check("7".equals(MibrTrafficOptions.value(I))&&"400".equals(MibrTrafficOptions.value(D))&&"2400".equals(MibrTrafficOptions.value(M))
              &&"30".equals(MibrTrafficOptions.value(B))&&"b".equals(MibrTrafficOptions.value(P)),"no file: defaults");
        write(opt,"MIBR_OPTIONS/1\nversion=1\nexport.id=abc\ncarplay_nav=on\ntelemetry_traffic_daily=250\ntelemetry_traffic_tfp_profile=zzz\ntelemetry_traffic_mb=x1\ncrc32=00000000\n");
        check("250".equals(MibrTrafficOptions.value(D))&&"b".equals(MibrTrafficOptions.value(P))&&"30".equals(MibrTrafficOptions.value(B)),"file values; junk falls back to the default");

        // set: refuses values outside the choices, builds the whole file with a valid crc32
        check(!MibrTrafficOptions.set(D,"999")&&!MibrTrafficOptions.set(P,"x")&&!MibrTrafficOptions.set(D,null)&&!MibrTrafficOptions.set(0,"250")&&!req.exists(),"invalid wishes refused");
        check(MibrTrafficOptions.set(D,"100")&&req.exists(),"set writes the request file");
        String t1=read(req);
        check(t1.startsWith("MIBR_OPTIONS/1\nversion=1\nexport.id=abc\ncarplay_nav=on\n")&&t1.indexOf("telemetry_traffic_daily=100\n")>0
              &&t1.indexOf("telemetry_traffic_daily=250")<0&&t1.indexOf("telemetry_traffic_mb=x1\n")>0&&crcOk(t1)&&t1.indexOf("crc32=00000000")<0,"request keeps the other lines, replaces the key, crc32 valid: "+t1);
        check("100".equals(MibrTrafficOptions.value(D)),"an unapplied request is what the row shows");
        check(MibrTrafficOptions.set(P,"sec")&&MibrTrafficOptions.set(I,"15"),"second and third change stack on the pending request");
        String t2=read(req);
        check(t2.indexOf("telemetry_traffic_daily=100\n")>0&&t2.indexOf("telemetry_traffic_tfp_profile=sec\n")>0&&t2.indexOf("telemetry_traffic_interval_min=15\n")>0&&crcOk(t2),"stacked request");
        check("sec".equals(MibrTrafficOptions.value(P))&&"15".equals(MibrTrafficOptions.value(I)),"stacked values shown");
        // the supervisor consumed the request: options.conf is what counts again
        req.delete();
        write(opt,t2);
        check("100".equals(MibrTrafficOptions.value(D))&&"15".equals(MibrTrafficOptions.value(I)),"applied values read from options.conf");

        // new keys: set / value / junk
        check(MibrTrafficOptions.set(F,"diesel")&&MibrTrafficOptions.set(R,"300")&&MibrTrafficOptions.set(N,"0")&&!MibrTrafficOptions.set(F,"super")&&!MibrTrafficOptions.set(R,"10")&&!MibrTrafficOptions.set(N,"7"),"new rows: valid wishes accepted, others refused");
        String t5=read(req);
        check(t5.indexOf("telemetry_fuel_type=diesel\n")>0&&t5.indexOf("telemetry_streetview_radius_m=300\n")>0&&t5.indexOf("telemetry_traffic_incidents_every=0\n")>0&&crcOk(t5),"new keys in the request: "+t5);
        check("diesel".equals(MibrTrafficOptions.value(F))&&"300".equals(MibrTrafficOptions.value(R))&&"0".equals(MibrTrafficOptions.value(N)),"new values shown");
        req.delete();
        write(opt,"MIBR_OPTIONS/1\nversion=1\ntelemetry_fuel_type=zzz\ntelemetry_streetview_radius_m=900\ntelemetry_traffic_incidents_every=9\ncrc32=00000000\n");
        check("e10".equals(MibrTrafficOptions.value(F))&&"150".equals(MibrTrafficOptions.value(R))&&"3".equals(MibrTrafficOptions.value(N)),"new keys: junk falls back to the default");
        write(opt,"MIBR_OPTIONS/1\nversion=1\ntelemetry_streetview_radius_m=175\ncrc32=00000000\n");
        check("175".equals(MibrTrafficOptions.value(R)),"in-range radius from the configurator is shown as is");
        opt.delete();

        // no usable file: a fresh MIBR_OPTIONS/1 with only this key
        opt.delete();
        check(MibrTrafficOptions.set(M,"1000"),"set without options.conf");
        String t3=read(req);
        check(t3.startsWith("MIBR_OPTIONS/1\nversion=1\ntelemetry_traffic_monthly=1000\ncrc32=")&&crcOk(t3),"fresh file: "+t3);
        // build alone: CRLF base, duplicate keys and an old crc are normalised
        String t4=MibrTrafficOptions.build("MIBR_OPTIONS/1\r\nversion=1\r\ntelemetry_traffic_mb=5\r\ntelemetry_traffic_mb=6\r\ncrc32=12345678\r\n","telemetry_traffic_mb","50");
        check(t4.startsWith("MIBR_OPTIONS/1\nversion=1\ntelemetry_traffic_mb=50\ncrc32=")&&t4.indexOf("=5\n")<0&&crcOk(t4),"normalised build: "+t4);
        check(MibrTrafficOptions.isRow("traffic.mb")&&!MibrTrafficOptions.isRow("traffic.today"),"row ids");
        // beta10.1: the Connect wizard PIN (options.conf connect_pin, 4 to 8 digits, default 1234)
        int PIN=MibrPopupEditorModel.CONNECT_PIN;
        MibrTrafficOptions.availableOverride=1;
        opt.delete();req.delete();
        check(MibrTrafficOptions.slot(PIN)==MibrTrafficOptions.PIN_SLOT&&MibrTrafficOptions.slot(MibrPopupEditorModel.NET_WLANSIM)==-1,"PIN has its own slot, the key after the connect rows stays WLAN with SIM");
        check("1234".equals(MibrTrafficOptions.defaultValue(PIN))&&"1234".equals(MibrTrafficOptions.value(PIN)),"PIN default 1234");
        write(opt,"MIBR_OPTIONS/1\nversion=1\nconnect_pin=0042\ncrc32=00000000\n");
        check("0042".equals(MibrTrafficOptions.value(PIN)),"a configurator PIN outside the menu list (leading zeros) is shown as is");
        write(opt,"MIBR_OPTIONS/1\nversion=1\nconnect_pin=12ab\ncrc32=00000000\n");
        check("1234".equals(MibrTrafficOptions.value(PIN)),"junk PIN falls back to the default");
        write(opt,"MIBR_OPTIONS/1\nversion=1\nconnect_pin=123456789\ncrc32=00000000\n");
        check("1234".equals(MibrTrafficOptions.value(PIN)),"nine digits fall back to the default");
        check(MibrTrafficOptions.validPin("1234")&&MibrTrafficOptions.validPin("00000000")&&!MibrTrafficOptions.validPin("123")&&!MibrTrafficOptions.validPin(null),"validPin");
        check(!MibrTrafficOptions.set(PIN,"5555")&&MibrTrafficOptions.set(PIN,"2580"),"the menu sets only its listed values");
        String tp=read(req);
        check(tp.indexOf("connect_pin=2580\n")>0&&crcOk(tp),"PIN request: "+tp);
        check("2580".equals(MibrTrafficOptions.value(PIN)),"a queued PIN is shown");
        check(new MibrDraftChoiceModel(PIN).labelFor("2580").equals("2580"),"PIN label is the PIN");
        MibrTrafficOptions.availableOverride=-1;
        System.out.println("MIBR_TRAFFIC_OPTIONS_TEST_PASS checks="+checks);
    }
}
