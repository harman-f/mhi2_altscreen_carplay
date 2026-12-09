package de.mibr.hmi;

/** Rows moved to another page by a later catalog (registry `moves`): a saved menu of an older catalog gets them moved, never duplicated. */
public final class MibrMenuMoveTest {
    private MibrMenuMoveTest(){}
    private static int checks;
    private static void check(boolean condition,String name){
        checks++;
        if(!condition)throw new AssertionError(name);
    }
    private static byte[] file(String entries,int catalog) throws Exception {
        String body="MIBR_MENU/1\ncatalog="+catalog+"\nbrand=skoda\nname=Test\n"+entries;
        byte[] b=body.getBytes("UTF-8");
        return (body+"crc32="+MibrMenuLayout.crc32(b,b.length)+"\n").getBytes("UTF-8");
    }
    private static MibrMenuLayout.Node child(MibrMenuLayout.Node page,String id){
        for(int i=0;i<page.children.size();i++){
            MibrMenuLayout.Node n=(MibrMenuLayout.Node)page.children.elementAt(i);
            if(id.equals(n.id))return n;
        }
        return null;
    }
    private static int count(MibrMenuLayout.Node page,String id){
        int n=0;
        for(int i=0;i<page.children.size();i++)if(id.equals(((MibrMenuLayout.Node)page.children.elementAt(i)).id))n++;
        return n;
    }
    private static int all(MibrMenuLayout.Node page,String id){
        int n=count(page,id);
        for(int i=0;i<page.children.size();i++){
            MibrMenuLayout.Node c=(MibrMenuLayout.Node)page.children.elementAt(i);
            if(c.kind==MibrMenuLayout.PAGE)n+=all(c,id);
        }
        return n;
    }
    public static void main(String[] args) throws Exception {
        MibrI18n.forced="de_DE";
        check(MibrMenuLayout.movedId.length==MibrMenuLayout.movedFrom.length&&MibrMenuLayout.movedId.length==MibrMenuLayout.movedTo.length&&
            MibrMenuLayout.movedId.length==MibrMenuLayout.movedSince.length,"generated move table is consistent");
        String[] sId=MibrMenuLayout.movedId,sFrom=MibrMenuLayout.movedFrom,sTo=MibrMenuLayout.movedTo;
        int[] sSince=MibrMenuLayout.movedSince;
        try{
            MibrMenuLayout.movedId=new String[]{"traffic.today","traffic.month","traffic.pause"};
            MibrMenuLayout.movedFrom=new String[]{"network","network","network"};
            MibrMenuLayout.movedTo=new String[]{"connect","connect","connect"};
            MibrMenuLayout.movedSince=new int[]{10,10,10};
            String saved="advanced\troot\t-\t\t\nnetwork\tadvanced\t-\t\t\ntraffic.today\tnetwork\tx\tHeute!\t\ntraffic.pause\tadvanced\t-\t\t\n";
            MibrMenuLayout mv=MibrMenuLayout.parse(file(saved,9));
            MibrMenuLayout.Node conn=mv.pageById("connect");
            MibrMenuLayout.Node net=mv.pageById("network");
            check(conn!=null&&conn.kind==MibrMenuLayout.PAGE&&net!=null,"both pages present");
            check(child(net,"traffic.today")==null&&child(conn,"traffic.today")!=null&&all(mv.root,"traffic.today")==1,"a row still on its old page moves, not duplicated");
            check(child(conn,"traffic.today").expert&&"Heute!".equals(child(conn,"traffic.today").title()),"expert flag and own title are kept");
            check(all(mv.root,"traffic.month")==0,"a row left out of the file stays out");
            check(child(mv.pageById("advanced"),"traffic.pause")!=null&&child(conn,"traffic.pause")==null&&all(mv.root,"traffic.pause")==1,"a row the user placed elsewhere stays");
            MibrMenuLayout same=MibrMenuLayout.parse(file(saved,10));
            check(all(same.root,"traffic.today")==1&&child(same.pageById("network"),"traffic.today")!=null,"a file of the current catalog is not touched");
        }finally{
            MibrMenuLayout.movedId=sId;MibrMenuLayout.movedFrom=sFrom;MibrMenuLayout.movedTo=sTo;MibrMenuLayout.movedSince=sSince;
        }
        System.out.println("MIBR_MENU_MOVE_TEST_PASS checks="+checks);
    }
}
