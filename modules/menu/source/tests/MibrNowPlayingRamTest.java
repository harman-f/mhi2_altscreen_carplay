package de.mibr.hmi;

/** Now-playing file (v1) reader: parsing, cover/title binding, rejection, unknown keys. */
public final class MibrNowPlayingRamTest {
    private static void check(boolean c,String name){if(!c)throw new AssertionError(name);}

    public static void main(String[] args){
        String t="v=1\nsrc=wireless\ngen=2\nseq=17\nstate=playing\ntitle=Song A\nartist=Band\nalbum=Rec=ord\napp=Music\nbundle=com.example.app\n"+
            "dur_ms=215000\npos_ms=1200\nart=mibr-np-cover-0badf00d.png\nart_crc=0badf00d\nart_w=256\nart_h=256\nart_title=Song A\nfuture.key=x\nend=1\n";
        MibrNowPlayingRam r=MibrNowPlayingRam.parse(t);
        check(r!=null&&r.gen==2L&&r.seq==17L&&"wireless".equals(r.src)&&"playing".equals(r.state),"header");
        check("Song A".equals(r.title)&&"Band".equals(r.artist)&&"Rec=ord".equals(r.album),"text, '=' inside a value");
        check(r.durMs==215000L&&r.posMs==1200L&&r.artW==256&&r.artH==256&&"0badf00d".equals(r.artCrc),"numbers");
        check(r.hasText()&&!r.isClear(),"has text");
        check("mibr-np-cover-0badf00d.png".equals(r.coverName()),"cover matches title");
        // cover of the previous title must not be shown
        MibrNowPlayingRam o=MibrNowPlayingRam.parse(t.replace("\ntitle=Song A","\ntitle=Song B"));
        check(o!=null&&o.hasText()&&o.coverName()==null,"cover of another title");
        check(MibrNowPlayingRam.parse(t.replace("art=mibr-np-cover-0badf00d.png","art="))!=null
            &&MibrNowPlayingRam.parse(t.replace("art=mibr-np-cover-0badf00d.png","art=")).coverName()==null,"no cover");
        check(MibrNowPlayingRam.parse(t.replace("art=mibr-np-cover-0badf00d.png","art=../etc/passwd")).coverName()==null,"path traversal");
        check(MibrNowPlayingRam.parse(t.replace("art=mibr-np-cover-0badf00d.png","art=/tmp/x.png")).coverName()==null,"absolute path");
        check(MibrNowPlayingRam.parse(t.replace("art=mibr-np-cover-0badf00d.png","art=other.png")).coverName()==null,"foreign name");
        // paused still shows, stopped / none clear
        check(MibrNowPlayingRam.parse(t.replace("state=playing","state=paused")).hasText(),"paused shows");
        check(MibrNowPlayingRam.parse(t.replace("state=playing","state=stopped")).isClear(),"stopped clears");
        MibrNowPlayingRam e=MibrNowPlayingRam.parse("v=1\nsrc=wired\ngen=2\nseq=18\nstate=none\ntitle=\nartist=\nend=1\n");
        check(e!=null&&e.isClear()&&!e.hasText()&&e.coverName()==null,"session end");
        // artist only
        MibrNowPlayingRam a=MibrNowPlayingRam.parse("v=1\nseq=1\nstate=playing\ntitle=\nartist=Radio\nend=1\n");
        check(a!=null&&a.hasText(),"artist only");
        // CRLF
        check(MibrNowPlayingRam.parse(t.replace("\n","\r\n")).title.equals("Song A"),"crlf");
        // rejections
        check(MibrNowPlayingRam.parse(t.substring(0,t.length()-6))==null,"torn write without end marker");
        check(MibrNowPlayingRam.parse(t.replace("v=1","v=2"))==null,"v != 1");
        check(MibrNowPlayingRam.parse(t.substring(4))==null,"missing v");
        check(MibrNowPlayingRam.parse(t.replace("seq=17\n",""))==null,"missing seq");
        check(MibrNowPlayingRam.parse(t.replace("state=playing\n",""))==null,"missing state");
        check(MibrNowPlayingRam.parse(t.replace("state=playing","state=buffering"))==null,"unknown state");
        check(MibrNowPlayingRam.parse(t.replace("dur_ms=215000","dur_ms=x"))==null,"bad number");
        check(MibrNowPlayingRam.parse(t.replace("art_crc=0badf00d","art_crc=xyz"))==null,"bad crc");
        check(MibrNowPlayingRam.parse(null)==null&&MibrNowPlayingRam.parse("")==null,"null/empty");
        StringBuffer big=new StringBuffer(t);
        while(big.length()<=MibrNowPlayingRam.MAX_BYTES)big.append("pad=0123456789\n");
        check(MibrNowPlayingRam.parse(big.toString())==null,"oversized");
        System.out.println("MIBR_NOW_PLAYING_RAM_TEST_PASS");
    }
}
