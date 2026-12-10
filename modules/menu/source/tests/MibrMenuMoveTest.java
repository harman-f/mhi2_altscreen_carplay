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
    private static void parents(MibrMenuLayout.Node n,java.util.Hashtable m){
        for(int i=0;i<n.children.size();i++){
            MibrMenuLayout.Node c=(MibrMenuLayout.Node)n.children.elementAt(i);
            check(m.put(c.id,n.id)==null,"row once: "+c.id);
            parents(c,m);
        }
    }
    private static MibrMenuLayout.Node find(MibrMenuLayout.Node n,String id){
        if(id.equals(n.id))return n;
        for(int i=0;i<n.children.size();i++){
            MibrMenuLayout.Node f=find((MibrMenuLayout.Node)n.children.elementAt(i),id);
            if(f!=null)return f;
        }
        return null;
    }
    private static String parentOf(MibrMenuLayout.Node root,String id){MibrMenuLayout.Node f=find(root,id);return f==null||f.parent==null?null:f.parent.id;}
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
        /* catalog 11 (six main pages): the standard menu of catalog 10 migrates to exactly the standard menu of this build */
        MibrMenuLayout old=MibrMenuLayout.parse(MibrMenuLayout.read(System.getProperty("mibr.menu.catalog10")));
        MibrMenuLayout now=MibrMenuLayout.parse(MibrMenuLayout.read(System.getProperty("mibr.menu.standard")));
        java.util.Hashtable po=new java.util.Hashtable(),pn=new java.util.Hashtable();
        parents(old.root,po);parents(now.root,pn);
        /* catalog10 still lists network.wlansim, whose row was dropped (owner decision 2026-12-10): it is skipped, nothing else */
        check(old.skipped<=1&&po.size()==pn.size()&&po.size()>140,"same number of rows after the migration: "+po.size()+" vs "+pn.size());
        for(java.util.Enumeration e=pn.keys();e.hasMoreElements();){
            String id=(String)e.nextElement();
            check(id.equals("root")||pn.get(id).equals(po.get(id)),"row "+id+" is on "+pn.get(id)+" after the migration (was "+po.get(id)+")");
        }
        check("root".equals(po.get("nav_main"))&&"nav_main".equals(po.get("navigation.surface"))&&"carplay_cp".equals(po.get("wireless_cp"))&&"cp_cockpit".equals(po.get("scaling"))
              &&"popups".equals(po.get("network.popup_carplay_media"))&&"advanced".equals(po.get("calib.image"))&&"vehicle_page".equals(po.get("vehicle.values")),"spot checks of the old to new mapping");
        /* a customised catalog-10 menu: the user's own place and his deletions survive */
        String custom="carplay_cp\troot\t-\t\t\ncp.zoom\tcarplay_cp\tx\tMein Zoom\t\nadvanced\troot\t-\t\t\nnav_lanes\tadvanced\t-\t\t\n";
        MibrMenuLayout cm=MibrMenuLayout.parse(file(custom,10));
        check(all(cm.root,"cp.zoom")==1&&all(cm.root,"nav_lanes")==1&&all(cm.root,"cp.fps")==0,"custom: no row doubled, a row left out of the file stays out");
        check("cp_cockpit".equals(parentOf(cm.root,"cp.zoom"))&&"Mein Zoom".equals(find(cm.root,"cp.zoom").title()),"custom: the moved row keeps title");
        check("advanced".equals(parentOf(cm.root,"nav_lanes")),"custom: a row the user placed on another page stays there");
        System.out.println("MIBR_MENU_MOVE_TEST_PASS checks="+checks);
    }
}
