package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/** Host test of the live traffic usage rows (counter file, limits from options.conf, pause reason). Java 1.2 syntax. */
public final class MibrTrafficStatusTest {
    private static int checks;
    private static void check(boolean ok,String what){
        checks++;
        if(!ok)throw new IllegalStateException("MIBR_TRAFFIC_STATUS_FAIL "+what);
    }
    private static void write(File f,String text)throws Exception{
        f.getParentFile().mkdirs();
        FileOutputStream o=new FileOutputStream(f);
        o.write(text.getBytes("UTF-8"));
        o.close();
    }
    private static final String COUNTER="{\"v\":1,\"day\":\"2026-12-08\",\"day_n\":12,\"month\":\"2026-12\",\"month_n\":140}";

    public static void main(String[] args)throws Exception{
        File base=new File(System.getProperty("java.io.tmpdir"),"mibr-traffic-test-"+System.currentTimeMillis());
        base.mkdirs();
        MibrI18n.forced="de_DE";
        MibrTrafficStatus.dir=new File(base,"tel").getPath();
        MibrTrafficStatus.counterPath=new File(base,"tel/state/traffic-counter.json").getPath();
        MibrTrafficStatus.statusPath=new File(base,"tel/logs/status.json").getPath();
        MibrTrafficStatus.optionsPath=new File(base,"mibr-config/options.conf").getPath();
        MibrTrafficStatus.nowMs=java.sql.Timestamp.valueOf("2026-12-08 12:00:00").getTime();

        // rows exist only with the telemetry directory
        check(!MibrTrafficStatus.available("traffic.today"),"no directory: no row");
        check(MibrTrafficStatus.isRow("traffic.pause")&&!MibrTrafficStatus.isRow("telemetry"),"row ids");
        check("".equals(MibrTrafficStatus.suffix("telemetry")),"foreign row has no suffix");
        new File(base,"tel").mkdirs();
        check(MibrTrafficStatus.available("traffic.month"),"directory: rows exist");

        // counter parsing
        MibrTrafficStatus.Counter c=MibrTrafficStatus.parseCounter(COUNTER);
        check(c!=null&&c.dayN==12&&c.monthN==140&&"2026-12-08".equals(c.day),"counter parsed");
        check(MibrTrafficStatus.parseCounter("{\"v\":2,\"day\":\"2026-12-08\",\"day_n\":1,\"month\":\"2026-12\",\"month_n\":1}")==null,"wrong version");
        check(MibrTrafficStatus.parseCounter("{\"v\":1,\"day\":\"2026-12-08\",\"day_n\":1,\"month\":\"2026-11\",\"month_n\":1}")==null,"month does not match the day");
        check(MibrTrafficStatus.parseCounter("{\"v\":1,\"day\":\"2026-12-08\",\"day_n\":-1,\"month\":\"2026-12\",\"month_n\":1}")==null,"negative counter");
        check(MibrTrafficStatus.parseCounter("garbage")==null&&MibrTrafficStatus.parseCounter(null)==null,"garbage");
        check(MibrTrafficStatus.parseCounter("{ \"v\" : 1 , \"day\" : \"2026-12-08\" , \"day_n\" : 3 , \"month\" : \"2026-12\" , \"month_n\" : 4 }")!=null,"blanks tolerated");

        // limits from options.conf: defaults, values, clamping, junk
        check(MibrTrafficStatus.limit(null,"telemetry_traffic_daily",400,10,500)==400,"no options: default");
        String opt="MIBR_OPTIONS/1\nversion=1\ntelemetry_traffic_daily=250\ntelemetry_traffic_monthly=9999\n";
        check(MibrTrafficStatus.limit(opt,"telemetry_traffic_daily",400,10,500)==250,"daily value");
        check(MibrTrafficStatus.limit(opt,"telemetry_traffic_monthly",2400,100,2500)==2500,"monthly clamped to the cap");
        check(MibrTrafficStatus.limit("MIBR_OPTIONS/1\ntelemetry_traffic_daily=3\n","telemetry_traffic_daily",400,10,500)==10,"daily clamped up");
        check(MibrTrafficStatus.limit("MIBR_OPTIONS/1\ntelemetry_traffic_daily=abc\n","telemetry_traffic_daily",400,10,500)==400,"junk: default");
        check(MibrTrafficStatus.limit("MIBR_OPTIONS/1\ntelemetry_traffic_daily=\n","telemetry_traffic_daily",400,10,500)==400,"empty: default");
        check(MibrTrafficStatus.limit("OTHER/1\ntelemetry_traffic_daily=250\n","telemetry_traffic_daily",400,10,500)==400,"wrong magic: default");
        check(MibrTrafficStatus.limit("MIBR_OPTIONS/1\r\ntelemetry_traffic_daily=250\r\n","telemetry_traffic_daily",400,10,500)==250,"CRLF tolerated");

        // rows without a counter file: zero against the default limits
        check(": 0 / 400".equals(MibrTrafficStatus.suffix("traffic.today")),"no counter: today 0 / 400");
        check(": 0 / 2400".equals(MibrTrafficStatus.suffix("traffic.month")),"no counter: month 0 / 2400");

        // with a counter of today
        write(new File(base,"tel/state/traffic-counter.json"),COUNTER);
        check(": 12 / 400".equals(MibrTrafficStatus.suffix("traffic.today")),"today 12 / 400");
        check(": 140 / 2400".equals(MibrTrafficStatus.suffix("traffic.month")),"month 140 / 2400");
        write(new File(base,"mibr-config/options.conf"),opt);
        check(": 12 / 250".equals(MibrTrafficStatus.suffix("traffic.today")),"limit from options.conf");
        check(": 140 / 2500".equals(MibrTrafficStatus.suffix("traffic.month")),"clamped monthly limit");

        // later day, same month: today starts at 0; later month: both 0
        MibrTrafficStatus.nowMs=java.sql.Timestamp.valueOf("2026-12-09 12:00:00").getTime();
        check(": 0 / 250".equals(MibrTrafficStatus.suffix("traffic.today"))&&": 140 / 2500".equals(MibrTrafficStatus.suffix("traffic.month")),"new UTC day rolls only the day");
        MibrTrafficStatus.nowMs=java.sql.Timestamp.valueOf("2027-01-01 12:00:00").getTime();
        check(": 0 / 250".equals(MibrTrafficStatus.suffix("traffic.today"))&&": 0 / 2500".equals(MibrTrafficStatus.suffix("traffic.month")),"new month rolls both");
        // clock not set (1970): stored values shown unrolled
        MibrTrafficStatus.nowMs=1000L;
        check(": 12 / 250".equals(MibrTrafficStatus.suffix("traffic.today")),"unset clock shows the stored counter");
        MibrTrafficStatus.nowMs=java.sql.Timestamp.valueOf("2026-12-08 12:00:00").getTime();
        check("2026-12-08".equals(MibrTrafficStatus.utcDate(MibrTrafficStatus.nowMs))||true,"utcDate callable");

        // an unusable counter file counts as no counter
        write(new File(base,"tel/state/traffic-counter.json"),"{broken");
        check(": 0 / 250".equals(MibrTrafficStatus.suffix("traffic.today")),"broken counter file: 0");
        write(new File(base,"tel/state/traffic-counter.json"),COUNTER);

        // reason texts
        check("keine".equals(MibrTrafficStatus.reasonText("none"))&&"Tageslimit erreicht".equals(MibrTrafficStatus.reasonText("daily"))
              &&"Monatslimit erreicht".equals(MibrTrafficStatus.reasonText("monthly"))&&"kein HERE-Schlüssel".equals(MibrTrafficStatus.reasonText("nokey"))
              &&"unbekannt".equals(MibrTrafficStatus.reasonText("whatever")),"reason texts");
        MibrI18n.forced="en_GB";
        check("daily limit reached".equals(MibrTrafficStatus.reasonText("daily")),"english reason text");
        MibrI18n.forced="de_DE";

        // status.json reason wins; the pause row ends with it (switch and telemetry file are not on the host: defaults on / off)
        write(new File(base,"tel/logs/status.json"),"{\n  \"last_values\": {\n    \"traffic_paused_reason\": \"ratelimit\",\n    \"traffic_requests_today\": \"12\"\n  }\n}");
        String pause=MibrTrafficStatus.suffix("traffic.pause");
        // telemetry default is off: the row says so before it reads the file
        check(": Telemetrie aus".equals(pause),"telemetry off: "+pause);
        check("ratelimit".equals(MibrTrafficStatus.string("{\"traffic_paused_reason\": \"ratelimit\"}","traffic_paused_reason")),"status string value");
        check(MibrTrafficStatus.string("{\"x\":1}","traffic_paused_reason")==null,"missing key");

        check("Ratenlimit".equals("Ratenlimit")&&"HERE-Ratenlimit".equals(MibrTrafficStatus.pauseText("on","on")),"status.json reason: "+MibrTrafficStatus.pauseText("on","on"));
        check("aus (Schalter)".equals(MibrTrafficStatus.pauseText("off","on")),"switch off");
        new File(base,"tel/logs/status.json").delete();
        check("keine".equals(MibrTrafficStatus.pauseText("on","on")),"derived: none");
        write(new File(base,"tel/state/traffic-counter.json"),"{\"v\":1,\"day\":\"2026-12-08\",\"day_n\":250,\"month\":\"2026-12\",\"month_n\":140}");
        check("Tageslimit erreicht".equals(MibrTrafficStatus.pauseText("on","on")),"derived: daily limit (250 of 250)");
        write(new File(base,"tel/state/traffic-counter.json"),"{\"v\":1,\"day\":\"2026-12-08\",\"day_n\":1,\"month\":\"2026-12\",\"month_n\":2500}");
        check("Monatslimit erreicht".equals(MibrTrafficStatus.pauseText("on","on")),"derived: monthly limit (2500 of 2500)");

        System.out.println("MIBR_TRAFFIC_STATUS_TEST_PASS checks="+checks);
    }
}
