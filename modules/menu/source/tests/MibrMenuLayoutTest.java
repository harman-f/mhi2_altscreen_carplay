package de.mibr.hmi;

/** The menu file: checks, placement, expert mode. */
public final class MibrMenuLayoutTest implements MibrCarPlayMenuModel.View {
    private String title;
    private String[] rows;
    public void show(int screen,String title,String[] rows,String detail){this.title=title;this.rows=rows;}

    private static void check(boolean condition,String name){
        if(!condition)throw new AssertionError(name);
    }
    private static byte[] file(String entries,int catalog) throws Exception {
        String body="MIBR_MENU/1\ncatalog="+catalog+"\nbrand=skoda\nname=Test\n"+entries;
        byte[] b=body.getBytes("UTF-8");
        return (body+"crc32="+MibrMenuLayout.crc32(b,b.length)+"\n").getBytes("UTF-8");
    }
    private static byte[] read(String path) throws Exception {
        byte[] b=MibrMenuLayout.read(path);
        check(b!=null,"read "+path);
        return b;
    }
    private static void write(java.io.File f,byte[] b) throws Exception {
        java.io.FileOutputStream out=new java.io.FileOutputStream(f);
        out.write(b);
        out.close();
    }
    private static String refused(byte[] b){
        try{MibrMenuLayout.parse(b);return null;}
        catch(MibrMenuLayout.Invalid bad){return bad.getMessage();}
    }
    private static MibrMenuLayout.Node child(MibrMenuLayout.Node page,String id){
        for(int i=0;i<page.children.size();i++){
            MibrMenuLayout.Node n=(MibrMenuLayout.Node)page.children.elementAt(i);
            if(id.equals(n.id))return n;
        }
        return null;
    }
    private static MibrMenuLayout.Node find(MibrMenuLayout.Node n,String id){
        if(id.equals(n.id))return n;
        for(int i=0;i<n.children.size();i++){
            MibrMenuLayout.Node f=find((MibrMenuLayout.Node)n.children.elementAt(i),id);
            if(f!=null)return f;
        }
        return null;
    }
    public static void main(String[] args) throws Exception {
        MibrI18n.forced="de_DE";
        byte[] known="123456789".getBytes("US-ASCII");
        check("cbf43926".equals(MibrMenuLayout.crc32(known,known.length)),"CRC-32 check value");
        byte[] standard=read(System.getProperty("mibr.menu.standard"));
        MibrMenuLayout s=MibrMenuLayout.parse(standard);
        check(s.skipped==0&&s.root.children.size()==6,"standard menu: the six main pages");
        /* catalog 11: Fahrzeugwerte is the first row of the Fahrzeug page, a fixed page that takes no entries */
        MibrMenuLayout.Node vehicle=child(child(s.root,"vehicle_page"),"vehicle.values");
        check(vehicle!=null&&vehicle.kind==MibrMenuLayout.VEHICLE&&vehicle.opens()&&vehicle.number>=0,"Fahrzeugwerte: on the Fahrzeug page, opens a page");
        check(s.page(vehicle.number)==vehicle&&"Fahrzeugwerte".equals(vehicle.title()),"Fahrzeugwerte page number and title");
        check("PARENT".equals(refused(file("vehicle.values\troot\t-\t\t\nnav_side\tvehicle.values\t-\t\t\n",7))),"a fixed page takes no children");
        /* a file of catalog 6 has no Fahrzeugwerte: the page is appended under Erweitert, never lost */
        MibrMenuLayout four=MibrMenuLayout.parse(file("advanced\troot\t-\t\t\n",6));
        check(child(find(four.root,"vehicle_page"),"vehicle.values")!=null&&four.skipped==0,"older file: Fahrzeugwerte arrives with its new page, never lost");
        MibrMenuLayout five=MibrMenuLayout.parse(file("advanced\troot\t-\t\t\nvehicle.values\troot\tx\t\t\n",7));
        check(find(five.root,"vehicle.values").expert&&find(five.root,"vehicle.values").parent==find(five.root,"vehicle_page")&&child(child(five.root,"advanced"),"vehicle.values")==null,"expert flag from the file is kept; the row follows its page to Fahrzeug (catalog 11 move)");
        check(child(child(s.root,"advanced"),"calib.image").key==MibrPopupEditorModel.CALIB_IMAGE,"calibration picture on System");
        check(child(child(s.root,"advanced"),"version")!=null&&child(child(s.root,"advanced"),"menu.load")!=null,"version and menu load on System");
        check(!child(child(s.root,"advanced"),"expert.mode").expert,"expert mode row is always visible");
        /* optional wireless module: its own page in the root menu, hidden while the module is not installed */
        MibrMenuLayout.Node wl=child(child(s.root,"carplay_cp"),"wireless_cp");
        check(wl!=null&&wl.kind==MibrMenuLayout.PAGE&&child(child(s.root,"advanced"),"wireless")==null,"wireless page under CarPlay, not in advanced");
        String[] pageIds={"wireless_status","wireless_conn","wireless_ctl"};
        check(wl.children.size()==pageIds.length,"wireless page holds the three sub-pages (net and diagnostics moved to Netzwerk and System)");
        for(int i=0;i<pageIds.length;i++){
            MibrMenuLayout.Node p=(MibrMenuLayout.Node)wl.children.elementAt(i);
            check(pageIds[i].equals(p.id)&&p.kind==MibrMenuLayout.PAGE,"sub-page "+pageIds[i]);
        }
        String[][] rows={
            {"wireless.status","wireless.phase","wireless.phone","wireless.channel","wireless.error"},
            {"wireless","wireless.hint","wireless.usb","wireless.auto","cp.follow","wireless.disconnect","wireless.forget","cp.forget"},
            {"wireless.keys","wireless.padmode","wireless.speed"}};
        for(int p=0;p<rows.length;p++){
            MibrMenuLayout.Node page=child(wl,pageIds[p]);
            check(page.children.size()==rows[p].length,"rows of "+pageIds[p]);
            for(int i=0;i<rows[p].length;i++)check(rows[p][i].equals(((MibrMenuLayout.Node)page.children.elementAt(i)).id),"order "+rows[p][i]);
        }
        check(child(child(wl,"wireless_conn"),"wireless").key==MibrPopupEditorModel.WIRELESS,"master switch on the connection page");
        check(child(child(wl,"wireless_status"),"wireless.status").kind==MibrMenuLayout.NOTE&&child(child(wl,"wireless_status"),"wireless.phone").kind==MibrMenuLayout.NOTE,"status rows are notes");
        MibrMenuLayout.Node wdiag=child(child(s.root,"advanced"),"wireless_diag");
        check(child(wdiag,"wireless.logs").kind==MibrMenuLayout.ACTION&&child(child(wl,"wireless_conn"),"wireless.disconnect").kind==MibrMenuLayout.ACTION&&
              child(child(wl,"wireless_conn"),"wireless.forget").kind==MibrMenuLayout.ACTION,"logs/disconnect/forget are actions");
        check(child(child(wl,"wireless_ctl"),"wireless.padmode").key==MibrPopupEditorModel.WL_PADMODE&&child(wdiag,"wireless.debug").key==MibrPopupEditorModel.WL_DEBUG,"list rows map to keys");
        /* catalog 11: CarPlay > Cockpit holds altscreen, zoom, FPS per display, scaling and safe areas; Telefon, Anrufe, Cover has its own page (one copy each) */
        MibrMenuLayout.Node cpTop=child(s.root,"carplay_cp");
        MibrMenuLayout.Node cockpit=child(cpTop,"cp_cockpit");
        MibrMenuLayout.Node media=child(cpTop,"cp_media");
        String[] cockpitRows={"carplay.enabled","viewarea.selected","cp.altscreen","cp.zoom","cp.fps","maxFPS","views","scaling","safe_voll","safe_wide","safe_center"};
        check(cpTop!=null&&cockpit!=null&&media!=null&&cockpit.kind==MibrMenuLayout.PAGE&&cockpit.children.size()==cockpitRows.length,"Cockpit page under CarPlay");
        for(int i=0;i<cockpitRows.length;i++)check(cockpitRows[i].equals(((MibrMenuLayout.Node)cockpit.children.elementAt(i)).id),"Cockpit page order "+cockpitRows[i]);
        String[] mediaRows={"cp.calls","cp.cover","cp.phone"};
        check(media.children.size()==mediaRows.length,"phone page rows");
        for(int i=0;i<mediaRows.length;i++)check(mediaRows[i].equals(((MibrMenuLayout.Node)media.children.elementAt(i)).id),"phone page order "+mediaRows[i]);
        check(child(cpTop,"cp.wireless").key==MibrPopupEditorModel.WIRELESS&&child(cockpit,"cp.fps").key==MibrPopupEditorModel.WL_FPS&&
              child(media,"cp.calls").key==MibrPopupEditorModel.CP_CALLS&&child(media,"cp.cover").key==MibrPopupEditorModel.CP_COVER&&
              child(child(wl,"wireless_conn"),"cp.forget").kind==MibrMenuLayout.ACTION,"CarPlay page rows map to keys");
        check(child(find(s.root,"views"),"safe_voll")==null&&child(child(s.root,"advanced"),"scaling")==null,"safe areas and scaling live under Cockpit only");
        check(MibrPopupEditorModel.durable(MibrPopupEditorModel.CP_CALLS)==MibrDurableSwitch.CARPLAY_CALLS&&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.CP_COVER)==MibrDurableSwitch.CARPLAY_COVER_COCKPIT&&
              "carplay_calls_cockpit".equals(MibrDurableSwitch.CARPLAY_CALLS.capability)&&"carplay_cover_cockpit".equals(MibrDurableSwitch.CARPLAY_COVER_COCKPIT.capability)&&
              "on".equals(MibrDurableSwitch.CARPLAY_CALLS.defaultValue())&&"on".equals(MibrDurableSwitch.CARPLAY_COVER_COCKPIT.defaultValue()),"calls/cover switches, default on");
        check("30".equals(MibrDurableSwitch.WIRELESS_FPS.defaultValue())&&MibrDurableSwitch.WIRELESS_FPS.valid("60")&&!MibrDurableSwitch.WIRELESS_FPS.valid("45"),"fps switch 30|60, default 30");
        check(child(child(s.root,"advanced"),"menu.load").kind==MibrMenuLayout.LOAD,"menu.load stays the load action");
        check(MibrPopupEditorModel.durable(MibrPopupEditorModel.WIRELESS)==MibrDurableSwitch.WIRELESS&&
              MibrPopupEditorModel.durableCheck(MibrPopupEditorModel.WIRELESS),"wireless is a durable checkbox");
        check("WIRELESS".equals(MibrDurableSwitch.WIRELESS.verb)&&"wireless".equals(MibrDurableSwitch.WIRELESS.capability),"wireless verb");
        check(MibrMenuFunctions.available("expert.mode")&&!MibrMenuFunctions.available("wireless")&&
              !MibrMenuFunctions.available("wireless.hint")&&!MibrMenuFunctions.available("wireless_cp")&&
              !MibrMenuFunctions.available("wireless_status")&&!MibrMenuFunctions.available("wireless.status"),"wireless entries need the installed module");
        MibrMenuLayout b=MibrMenuLayout.parse(MibrMenuCatalog.BASIC.getBytes("UTF-8"));
        check(b.root.children.size()==2&&child(b.root,"version")!=null&&child(b.root,"advanced").children.size()==1&&child(child(b.root,"advanced"),"menu.load")!=null,"basic menu holds only version and menu load");

        /* every catalog function has a row in this build */
        for(int i=0;i<MibrMenuCatalog.IDS.length;i++){
            String kind=MibrMenuCatalog.KINDS[i];
            if(!kind.endsWith("page")&&!"hint".equals(kind)&&!"action".equals(kind)&&!"status".equals(kind))
                check(MibrMenuFunctions.key(MibrMenuCatalog.IDS[i])>=0,"function "+MibrMenuCatalog.IDS[i]);
        }

        /* damage */
        byte[] flipped=(byte[])standard.clone();
        flipped[40]^=1;
        check("CHECKSUM".equals(refused(flipped)),"flipped byte");
        byte[] cut=new byte[standard.length-1];
        System.arraycopy(standard,0,cut,0,cut.length);
        check("CHECKSUM".equals(refused(cut)),"cut file");
        check("EMPTY".equals(refused(null))&&"EMPTY".equals(refused(new byte[0])),"no file");
        check("TOO_LARGE".equals(refused(new byte[MibrMenuLayout.MAX_BYTES+1])),"size");
        check("FORMAT".equals(refused("x\ncrc32=00000000\n".getBytes("US-ASCII")))||
              "CHECKSUM".equals(refused("x\ncrc32=00000000\n".getBytes("US-ASCII"))),"magic");

        /* structure */
        check("PARENT".equals(refused(file("nav_side\tnav_hints\t-\t\t\n",2))),"parent must come first");
        check("PARENT".equals(refused(file("version\troot\t-\t\t\nnav_side\tversion\t-\t\t\n",2))),"fixed page takes no children");
        check("DUPLICATE".equals(refused(file("nav_side\troot\t-\t\t\nnav_side\troot\t-\t\t\n",2))),"unique IDs");
        check("TITLE".equals(refused(file("page.1\troot\t-\t\t\n",2))),"new page needs titles");
        check("FIELDS".equals(refused(file("nav_side\troot\t-\t\n",2))),"five fields");
        check("FIELDS".equals(refused(file("nav_side\troot\tq\t\t\n",2))),"flags");
        check("DEPTH".equals(refused(file("page.1\troot\t-\ta\ta\npage.2\tpage.1\t-\ta\ta\npage.3\tpage.2\t-\ta\ta\npage.4\tpage.3\t-\ta\ta\npage.5\tpage.4\t-\ta\ta\npage.6\tpage.5\t-\ta\ta\n",2))),"depth");

        check("EXPERT_LOCKED".equals(refused(file("version\troot\tx\t\t\n",2))),"version is never expert only");
        check("EXPERT_LOCKED".equals(refused(file("page.1\troot\tx\ta\ta\nmenu.load\tpage.1\t-\t\t\n",2))),"nor through its page");

        /* placement, titles, unknown IDs, required rows */
        MibrMenuLayout m=MibrMenuLayout.parse(file(
            "root\t-\t-\tMein Menü\tMy menu\n"+
            "page.1\troot\t-\tNavi\tNav\n"+
            "nav_side\tpage.1\t-\tStraßen\tStreets\n"+
            "future.page\tpage.1\t-\t\t\n"+
            "future.row\tfuture.page\t-\t\t\n"+
            "nav_lanes\troot\tx\t\t\n"+
            "hint.1\tpage.1\t-\tText\tText\n",2));
        check(m.skipped==2,"unknown IDs reported");
        /* r15k: an old stored menu that still carries the removed "gps.demo" row (valid CRC) loads; the id is skipped. */
        MibrMenuLayout withGps=MibrMenuLayout.parse(file(
            "root\t-\t-\tAlt\tOld\n"+
            "advanced\troot\t-\t\t\n"+
            "gps.demo\tadvanced\t-\tDemo-GPS-Position\tDemo GPS location\n"+
            "nav_side\troot\t-\t\t\n",2));
        check(withGps.skipped==1&&child(withGps.root,"gps.demo")==null&&child(withGps.root,"nav_side")!=null,"removed gps.demo id in an old menu file is skipped, not refused");
        check("Mein Menü".equals(m.root.title()),"menu title");
        MibrMenuLayout.Node page=child(m.root,"page.1");
        check("Straßen".equals(child(page,"nav_side").title())&&child(page,"nav_side").key==MibrPopupEditorModel.NAV_SIDE,"moved and renamed");
        check(child(page,"hint.1").kind==MibrMenuLayout.NOTE,"free hint");
        check(child(m.root,"nav_lanes").expert,"expert flag");
        check(child(m.root,"menu.load")!=null&&child(m.root,"version")!=null&&child(m.root,"expert.mode")!=null,"required rows come back");
        check(child(m.root,"carplay_nav")==null,"a function not in the file is unused");
        /* a function newer than the file is not lost */
        MibrMenuLayout newer=MibrMenuLayout.parse(file("advanced\troot\t-\t\t\n",1));
        check(child(child(newer.root,"advanced"),"calib.image")!=null,"new function appended");
        MibrMenuLayout.Node lateWl=find(newer.root,"wireless_cp");
        MibrMenuLayout.Node lateDiag=find(newer.root,"wireless_diag");
        check(lateWl!=null&&child(child(lateWl,"wireless_status"),"wireless.status")!=null&&lateDiag!=null&&child(lateDiag,"wireless.logs")!=null&&child(child(newer.root,"advanced"),"wireless.logs")==null,
              "a page of a later catalog brings its rows along instead of spreading them");

        /* calibration marker */
        java.io.File marker=java.io.File.createTempFile("mibr-calib",".enabled");
        marker.delete();
        MibrCalibration.marker=marker.getPath();
        check(!MibrCalibration.on(),"off without the marker");
        MibrCalibration.set(true);
        check(MibrCalibration.on(),"on with the marker");
        MibrCalibration.set(false);
        check(!MibrCalibration.on(),"off again");
        check("off".equals(MibrCalibration.get()),"get: off without the marker");
        /* pattern ids round-trip; the marker content is the id */
        String[] ids={"grid","black","white","contrast","motion"};
        for(int i=0;i<ids.length;i++){
            MibrCalibration.set(ids[i]);
            check(MibrCalibration.on()&&ids[i].equals(MibrCalibration.get()),"round trip "+ids[i]);
            check(ids[i].concat("\n").equals(new String(read(marker.getPath()),"ISO-8859-1")),"marker content "+ids[i]);
        }
        MibrCalibration.set("off");
        check(!marker.exists()&&"off".equals(MibrCalibration.get()),"off deletes the marker");
        /* old toggle marker: "1", empty or unknown content is the grid */
        write(marker,"1".getBytes("ISO-8859-1"));check("grid".equals(MibrCalibration.get()),"legacy 1 is grid");
        write(marker,new byte[0]);check("grid".equals(MibrCalibration.get()),"empty is grid");
        write(marker,"bogus\n".getBytes("ISO-8859-1"));check("grid".equals(MibrCalibration.get()),"unknown is grid");
        write(marker,"white\n".getBytes("ISO-8859-1"));check("white".equals(MibrCalibration.get()),"readback with newline");
        MibrCalibration.set(true);check("grid".equals(MibrCalibration.get()),"set(true) is grid");
        MibrCalibration.set("bogus");check("grid".equals(MibrCalibration.get()),"set(unknown) is grid");
        MibrCalibration.set(false);check(!marker.exists(),"set(false) deletes the marker");
        check(!new MibrPopupEditorModel().directToggle(MibrPopupEditorModel.CALIB_IMAGE),"no longer a checkbox");
        MibrPopupEditorModel calib=new MibrPopupEditorModel();
        calib.setAvailable(true);
        calib.readback(MibrPopupEditorModel.CALIB_IMAGE,"off");
        check(!calib.toggle(MibrPopupEditorModel.CALIB_IMAGE),"no toggle");
        String[] copts=calib.options(MibrPopupEditorModel.CALIB_IMAGE);
        check(copts.length==6&&"off".equals(copts[0])&&"grid".equals(copts[1])&&"black".equals(copts[2])&&"white".equals(copts[3])&&"contrast".equals(copts[4])&&"motion".equals(copts[5]),"six ordered options");
        check(calib.open(MibrPopupEditorModel.CALIB_IMAGE),"the row opens a popup");
        check(calib.choose(4)&&"contrast".equals(calib.draft(MibrPopupEditorModel.CALIB_IMAGE)),"choosing drafts the id");
        check("Weiß".equals(calib.label(MibrPopupEditorModel.CALIB_IMAGE,"white"))&&"Aus".equals(calib.label(MibrPopupEditorModel.CALIB_IMAGE,"off")),"labels de");

        /* expert mode */
        MibrExpert.session(false);
        check(!MibrExpert.on()&&"off".equals(MibrExpert.choice()),"off by default");
        MibrExpert.session(true);
        check(MibrExpert.on()&&"session".equals(MibrExpert.choice()),"until restart");
        MibrExpert.session(false);

        /* no stored file: the basic menu with a note */
        java.io.File stored=java.io.File.createTempFile("mibr-menu",".conf");
        stored.delete();
        stored.deleteOnExit();
        MibrMenuLayout.storedPath=stored.getPath();
        MibrMenuLayoutTest view=new MibrMenuLayoutTest();
        MibrCarPlayMenuModel menu=new MibrCarPlayMenuModel(view);
        menu.open();
        check(view.rows.length==3&&view.rows[0].indexOf("Kein Menü gespeichert")>=0&&menu.noteRow(0)&&"Version".equals(view.rows[1]),"basic menu with a note");
        menu.select(2);
        check(view.rows.length==1&&"Menü laden: Grundmenü".equals(view.rows[0])&&menu.loadRow(0),"only menu load");
        menu.back();

        /* a damaged file: same menu, the reason on top */
        write(stored,"damaged\n".getBytes("US-ASCII"));
        MibrMenuLayout.loaded();
        menu.open();
        check(view.rows[0].equals("Standardmenü wiederhergestellt")&&view.rows[1].indexOf("Menüdatei defekt (CHECKSUM)")>=0,"the restored notice leads once, then the damage is named: "+view.rows[0]+" | "+view.rows[1]);

        /* the restored notice lives as long as the menu model: a fresh model for the next case */
        menu.close();
        menu=new MibrCarPlayMenuModel(view);
        /* a stored file with expert entries: the switch comes along, the entries follow it */ /* current catalog: nothing newer is appended to the page */
        write(stored,file("advanced\troot\t-\t\t\nnav_lanes\tadvanced\tx\t\t\nmenu.load\tadvanced\t-\t\t\nversion\troot\t-\t\t\n",MibrMenuCatalog.CATALOG));
        MibrMenuLayout.forget();
        menu.open();
        check(view.rows.length==2&&"System".equals(view.rows[0]),"no note with a good file: "+java.util.Arrays.asList(view.rows));
        menu.select(0);
        check(view.rows.length==2&&"Expertenmodus".equals(view.rows[1])&&menu.keyForRow(1)==MibrPopupEditorModel.EXPERT_MODE,"expert entry hidden");
        check(view.rows[0].equals("Menü laden: aus Datei"),"status from file");
        MibrExpert.session(true);
        menu.refresh();
        check(view.rows.length==3&&"Spurempfehlung".equals(view.rows[0]),"expert entry shown");
        MibrPopupEditorModel editor=new MibrPopupEditorModel();
        check(editor.options(MibrPopupEditorModel.EXPERT_MODE).length==3&&"Bis Neustart".equals(editor.label(MibrPopupEditorModel.EXPERT_MODE,"session")),"three choices");
        MibrExpert.session(false);
        menu.refresh();
        check(view.rows.length==2,"expert entry gone again");

        /* an older file may carry the expert flag on the switch itself */
        MibrMenuLayout older=MibrMenuLayout.parse(file("advanced\troot\t-\t\t\nexpert.mode\tadvanced\tx\t\t\n",2));
        check(!child(child(older.root,"advanced"),"expert.mode").expert,"the switch is never hidden");

        /* a load replaces the tree */
        menu.close();menu.open();menu.select(0);
        MibrCarPlayMenuModel.Snapshot old=menu.snapshot();
        MibrMenuLayout.loaded();
        menu.refresh();
        check(menu.screen()==MibrCarPlayMenuModel.CATEGORIES,"back to the main list");
        menu.select(0);
        menu.restore(old);
        check(menu.screen()==MibrCarPlayMenuModel.CATEGORIES,"a snapshot of the old tree opens the main list");
        System.out.println("MIBR_MENU_LAYOUT_PASS");
    }
}
