package de.mibr.hmi;

/** Call-state file (v1) reader: parsing, rejection, unknown keys. */
public final class MibrCallRamTest {
    private static void check(boolean c,String name){if(!c)throw new AssertionError(name);}

    public static void main(String[] args){
        String t="v=1\nsrc=wireless\ngen=3\nseq=42\noperator=Testnet\nsignal=4\nreg=4\nairplane=0\ncalls=2\n"+
            "c.0.id=U-1\nc.0.status=3\nc.0.dir=0\nc.0.number=+491701234567\nc.0.name=Alice\n"+
            "c.1.id=U-2\nc.1.status=2\nc.1.dir=1\nc.1.number=\nc.1.name=\nfuture.key=x\nend=1\n";
        MibrCallRam r=MibrCallRam.parse(t);
        check(r!=null&&r.gen==3L&&r.seq==42L&&"wireless".equals(r.src),"header");
        check("Testnet".equals(r.operator)&&r.signal==4&&r.reg==4&&!r.airplane&&r.hasNetwork(),"network");
        check(r.count==2&&"U-1".equals(r.id[0])&&r.status[0]==3&&r.dir[0]==0&&"Alice".equals(r.name[0]),"call 0");
        check(r.status[1]==2&&r.dir[1]==1&&r.number[1].length()==0,"call 1 held, no number");
        // session end
        MibrCallRam e=MibrCallRam.parse("v=1\nsrc=wired\ngen=3\nseq=43\noperator=\nsignal=\nreg=0\nairplane=0\ncalls=0\nend=1\n");
        check(e!=null&&e.count==0&&e.signal==MibrCallRam.UNKNOWN&&!e.hasNetwork(),"empty session");
        // CRLF and '=' inside a value
        MibrCallRam c=MibrCallRam.parse("v=1\r\nseq=1\r\ncalls=1\r\nc.0.id=a=b\r\nc.0.status=1\r\nend=1\r\n");
        check(c!=null&&"a=b".equals(c.id[0])&&c.dir[0]==2,"crlf, value with =, default dir unknown");
        // rejections
        check(MibrCallRam.parse(t.substring(0,t.length()-6))==null,"torn write without end marker");
        check(MibrCallRam.parse(t.replace("v=1","v=2"))==null,"v != 1");
        check(MibrCallRam.parse(t.substring(4))==null,"missing v");
        check(MibrCallRam.parse(t.replace("seq=42\n",""))==null,"missing seq");
        check(MibrCallRam.parse(t.replace("calls=2","calls=8"))==null,"too many calls");
        check(MibrCallRam.parse(t.replace("calls=2","calls=x"))==null,"bad count");
        check(MibrCallRam.parse(t.replace("c.1.id=U-2","c.1.id=U-1"))==null,"duplicate id");
        check(MibrCallRam.parse(t.replace("c.1.id=U-2\n",""))==null,"missing id");
        check(MibrCallRam.parse(t.replace("c.0.status=3","c.0.status=9"))==null,"bad status");
        check(MibrCallRam.parse(t.replace("signal=4","signal=6"))==null,"bad signal");
        check(MibrCallRam.parse(null)==null&&MibrCallRam.parse("")==null,"null/empty");
        System.out.println("MIBR_CALL_RAM_TEST_PASS");
    }
}
