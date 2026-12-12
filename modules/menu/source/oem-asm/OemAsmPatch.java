import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/**
 * ASM patcher: applies the MIBR hooks to the EXACT OEM classes (lsd.jxe converted by LuKa jxe2jar), instead of
 * recompiling decompiled sources. Every patch is a call-site insert or a prologue insert, so every other constant of
 * the class stays bit-identical to the OEM (the constant gate proves it). A patch with an unexpected occurrence count
 * fails closed (exit 1).
 *
 * usage: java -cp asm.jar:asm-tree.jar OemAsmPatch.java OEM_JAR OUT_DIR
 * writes OUT_DIR/<internal name>.class for the six patched classes and prints one PATCH line per applied patch.
 */
public class OemAsmPatch {
    static final String POPUP_GATE = "de/mibr/hmi/MibrPopupGate";
    static final String WLAN_GATE = "de/mibr/hmi/MibrWlanSimGate";
    static final String BAT_STAGE = "de/mibr/hmi/MibrCarPlayBatteryLevelStage";
    static final String BAT = "de/mibr/hmi/MibrPhoneBattery";
    static final String WLAN = "de/vw/mib/asl/internal/connectivity/StateWLANMain";
    static final String NET = "de/vw/mib/asl/internal/connectivity/TargetASLNetworking";
    static final String DISP = "de/vw/mib/event/internal/dispatcher/SystemEventDispatcherImpl";
    static final String SETTER = "de/vw/mib/asl/internal/phone/TargetASLPhoneSetter";
    static final String BIND = "de/vw/mib/bap/mqbab2/telephone/functions/carplay/TelephoneBindingFactoryCarPlay";
    static final String SUPPORT = "de/vw/mib/bap/mqbab2/telephone/functions/carplay/MobileServiceSupportCarPlay";
    static final String[] CLASSES = {WLAN, NET, DISP, SETTER, BIND, SUPPORT};
    static final int OEM_SIM_DATAONLY_EVENT = 1410020;

    static void fail(String m) { System.err.println("OEM_ASM_PATCH_FAIL " + m); System.exit(1); }
    static void ok(String label, int n) { System.out.println("PATCH " + label + " count=" + n); }

    static MethodNode method(ClassNode cn, String name, String desc) {
        for (Object o : cn.methods) {
            MethodNode m = (MethodNode) o;
            if (m.name.equals(name) && m.desc.equals(desc)) return m;
        }
        fail("method missing " + cn.name + "." + name + desc);
        return null;
    }

    static InsnList list(AbstractInsnNode... n) {
        InsnList l = new InsnList();
        for (AbstractInsnNode a : n) l.add(a);
        return l;
    }

    static boolean isMethod(AbstractInsnNode a, int op, String name, String desc) {
        return a.getOpcode() == op && ((MethodInsnNode) a).name.equals(name) && ((MethodInsnNode) a).desc.equals(desc);
    }

    // StateWLANMain.dsiWLANUpdateRole: isSimOrSurfstickInserted() -> filterSimAp(isSimOrSurfstickInserted())
    static void wlan(ClassNode cn) {
        MethodNode m = method(cn, "dsiWLANUpdateRole", "(II)V");
        int n = 0;
        for (AbstractInsnNode a : m.instructions.toArray()) {
            if (a.getOpcode() == Opcodes.INVOKESTATIC && ((MethodInsnNode) a).name.equals("isSimOrSurfstickInserted")
                    && ((MethodInsnNode) a).desc.equals("()Z")) {
                m.instructions.insert(a, new MethodInsnNode(Opcodes.INVOKESTATIC, WLAN_GATE, "filterSimAp", "(Z)Z", false));
                n++;
            }
        }
        if (n != 2) fail("WLAN_SIM_ROLE_GATE expected 2 got " + n);
        ok("WLAN_SIM_ROLE_GATE", n);
    }

    // SystemEventDispatcherImpl.onSystemEvent(I): prologue "if (MibrPopupGate.onEvent(id)) return;"
    static void dispatcher(ClassNode cn) {
        MethodNode m = method(cn, "onSystemEvent", "(I)V");
        if ((m.access & Opcodes.ACC_STATIC) != 0) fail("onSystemEvent static");
        LabelNode go = new LabelNode();
        m.instructions.insert(list(new VarInsnNode(Opcodes.ILOAD, 1),
                new MethodInsnNode(Opcodes.INVOKESTATIC, POPUP_GATE, "onEvent", "(I)Z", false),
                new JumpInsnNode(Opcodes.IFEQ, go), new InsnNode(Opcodes.RETURN), go));
        ok("EVENT_DISPATCHER_POPUP_GATE", 1);
    }

    // TargetASLNetworking.dsiDataConfigurationUpdateDataRequest(II)V: internet popup answer allow / deny, else stock
    static void networking(ClassNode cn) {
        MethodNode m = method(cn, "dsiDataConfigurationUpdateDataRequest", "(II)V");
        AbstractInsnNode after = null;
        FieldInsnNode confirm = null, dsiConf = null;
        MethodInsnNode accept = null;
        for (AbstractInsnNode a : m.instructions.toArray()) {
            if (after == null && a.getOpcode() == Opcodes.INVOKESTATIC && ((MethodInsnNode) a).name.equals("writeBooleanToDatapool")) after = a;
            if (a.getOpcode() == Opcodes.GETFIELD) {
                FieldInsnNode f = (FieldInsnNode) a;
                if (f.name.equals("confirmInternetConnection")) confirm = f;
                if (f.name.equals("dsiDataConfiguration")) dsiConf = f;
            }
            if (a.getOpcode() == Opcodes.INVOKEINTERFACE && ((MethodInsnNode) a).name.equals("acceptDataRequest")) accept = (MethodInsnNode) a;
        }
        if (after == null || confirm == null || dsiConf == null || accept == null) fail("NETWORKING anchors");
        int ldc = 0;
        for (AbstractInsnNode a : m.instructions.toArray())
            if (a instanceof LdcInsnNode && Integer.valueOf(210005).equals(((LdcInsnNode) a).cst)) ldc++;
        if (ldc != 1) fail("NETWORKING ldc 210005 expected 1 got " + ldc);
        MethodNode blocked = method(cn, "onInternetBlockedByUserChanged", "(Z)V");
        int blockedOp = (blocked.access & Opcodes.ACC_PRIVATE) != 0 ? Opcodes.INVOKESPECIAL : Opcodes.INVOKEVIRTUAL;
        int local = m.maxLocals;
        LabelNode notAllow = new LabelNode(), stock = new LabelNode();
        InsnList l = new InsnList();
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, POPUP_GATE, "internetMode", "()I", false));
        l.add(new VarInsnNode(Opcodes.ISTORE, local));
        for (int mode = 1; mode <= 2; mode++) {
            LabelNode next = mode == 1 ? notAllow : stock;
            l.add(new VarInsnNode(Opcodes.ILOAD, local));
            l.add(new InsnNode(mode == 1 ? Opcodes.ICONST_1 : Opcodes.ICONST_2));
            l.add(new JumpInsnNode(Opcodes.IF_ICMPNE, next));
            int v = mode == 1 ? Opcodes.ICONST_1 : Opcodes.ICONST_0;
            l.add(new VarInsnNode(Opcodes.ALOAD, 0)); l.add(new InsnNode(v));
            l.add(new FieldInsnNode(Opcodes.PUTFIELD, cn.name, "confirmInternetConnection", confirm.desc));
            l.add(new VarInsnNode(Opcodes.ALOAD, 0));
            l.add(new FieldInsnNode(Opcodes.GETFIELD, cn.name, "dsiDataConfiguration", dsiConf.desc));
            l.add(new IntInsnNode(Opcodes.BIPUSH, 100)); l.add(new InsnNode(v));
            l.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, accept.owner, accept.name, accept.desc, true));
            l.add(new VarInsnNode(Opcodes.ALOAD, 0)); l.add(new InsnNode(mode == 1 ? Opcodes.ICONST_0 : Opcodes.ICONST_1));
            l.add(new MethodInsnNode(blockedOp, cn.name, "onInternetBlockedByUserChanged", "(Z)V", false));
            l.add(new InsnNode(Opcodes.RETURN));
            if (mode == 1) l.add(notAllow);
        }
        l.add(stock);
        m.instructions.insert(after, l);
        ok("NETWORKING_INTERNET_POPUP_GATE", 1);
    }

    // TargetASLPhoneSetter: FF74 blocks of setCarPlayConnected / setAndroidAutoConnected: skip the SIM data-only persistence write
    // and the "SIM data only" notice (OEM event 1410020) while MibrPopupGate.keepSimMode().
    static void setter(ClassNode cn) {
        int methods = 0, persists = 0, events = 0;
        for (Object o : cn.methods) {
            MethodNode m = (MethodNode) o;
            boolean ff74 = false;
            AbstractInsnNode[] ins = m.instructions.toArray();
            for (int i = 1; i < ins.length; i++)
                if (ins[i].getOpcode() == Opcodes.INVOKEINTERFACE && ((MethodInsnNode) ins[i]).name.equals("isFeatureFlagSet")
                        && ins[i - 1] instanceof IntInsnNode && ((IntInsnNode) ins[i - 1]).operand == 74) ff74 = true;
            if (!ff74) continue;
            methods++;
            for (int i = 0; i < ins.length; i++) {
                if (ins[i].getOpcode() == Opcodes.INVOKEVIRTUAL && ((MethodInsnNode) ins[i]).name.equals("setConnectedSimDataOnlyStateDifferentThanAdaptationDefault")) {
                    int s = i;
                    while (s >= 0 && !(ins[s].getOpcode() == Opcodes.GETSTATIC && ((FieldInsnNode) ins[s]).name.equals("persistence"))) s--;
                    if (s < 0) fail("SETTER persistence getstatic");
                    guard(m, ins[s], ins[i]);
                    persists++;
                } else if (ins[i].getOpcode() == Opcodes.INVOKEVIRTUAL && ((MethodInsnNode) ins[i]).name.equals("sendHMIEvent") && i >= 2
                        && ins[i - 1] instanceof LdcInsnNode && Integer.valueOf(OEM_SIM_DATAONLY_EVENT).equals(((LdcInsnNode) ins[i - 1]).cst)
                        && ins[i - 2].getOpcode() == Opcodes.ALOAD) {
                    guard(m, ins[i - 2], ins[i]);
                    events++;
                }
            }
        }
        if (methods != 2 || persists != 2 || events != 2) fail("SETTER methods/persist/events = " + methods + "/" + persists + "/" + events);
        ok("PHONE_SETTER_KEEP_SIM_MODE", methods);
    }

    static void guard(MethodNode m, AbstractInsnNode first, AbstractInsnNode last) {
        LabelNode skip = new LabelNode();
        m.instructions.insertBefore(first, list(new MethodInsnNode(Opcodes.INVOKESTATIC, POPUP_GATE, "keepSimMode", "()Z", false),
                new JumpInsnNode(Opcodes.IFNE, skip)));
        m.instructions.insert(last, skip);
    }

    // TelephoneBindingFactoryCarPlay.createNewMobileBatteryLevelStage: "return null" -> "return MibrCarPlayBatteryLevelStage.newLevelStage()"
    static void binding(ClassNode cn) {
        MethodNode m = method(cn, "createNewMobileBatteryLevelStage", "()Lde/vw/mib/bap/mqbab2/common/api/stages/BAPStage;");
        int n = 0;
        for (AbstractInsnNode a : m.instructions.toArray())
            if (a.getOpcode() == Opcodes.ACONST_NULL) {
                m.instructions.set(a, new MethodInsnNode(Opcodes.INVOKESTATIC, BAT_STAGE, "newLevelStage",
                        "()Lde/vw/mib/bap/mqbab2/common/api/stages/BAPStage;", false));
                n++;
            }
        if (n != 1) fail("BATTERY_BINDING expected 1 got " + n);
        ok("PHONE_BATTERY_BINDING_STAGE", n);
    }

    // MobileServiceSupportCarPlay: fctMobileBatteryLevelSupported = false -> = MibrPhoneBattery.enabled()
    static Set<String> supportChanged = new TreeSet<String>();
    static void support(ClassNode cn) {
        int n = 0;
        for (Object o : cn.methods) {
            MethodNode m = (MethodNode) o;
            for (AbstractInsnNode a : m.instructions.toArray()) {
                if (a.getOpcode() == Opcodes.PUTFIELD && ((FieldInsnNode) a).name.equals("fctMobileBatteryLevelSupported")) {
                    AbstractInsnNode p = a.getPrevious();
                    if (p.getOpcode() != Opcodes.ICONST_0) fail("SUPPORT value is not iconst_0 in " + m.name);
                    m.instructions.set(p, new MethodInsnNode(Opcodes.INVOKESTATIC, BAT, "enabled", "()Z", false));
                    supportChanged.add(m.name);
                    n++;
                }
            }
        }
        if (n != 1) fail("BATTERY_SUPPORT expected 1 got " + n);
        ok("PHONE_BATTERY_SUPPORT_FLAG", n);
    }


    // ---- self check: everything except the expected patched methods must be identical to the OEM class ----
    static String sig(MethodNode m) {
        Map<LabelNode, Integer> idx = new HashMap<LabelNode, Integer>();
        StringBuilder sb = new StringBuilder(m.access + " " + m.name + m.desc + " " + m.maxStack + "/" + m.maxLocals + "\n");
        for (AbstractInsnNode a : m.instructions.toArray()) if (a instanceof LabelNode) idx.put((LabelNode) a, idx.size());
        for (AbstractInsnNode a : m.instructions.toArray()) {
            sb.append(a.getOpcode()).append(' ');
            if (a instanceof MethodInsnNode) { MethodInsnNode x = (MethodInsnNode) a; sb.append(x.owner + "." + x.name + x.desc + x.itf); }
            else if (a instanceof FieldInsnNode) { FieldInsnNode x = (FieldInsnNode) a; sb.append(x.owner + "." + x.name + x.desc); }
            else if (a instanceof TypeInsnNode) sb.append(((TypeInsnNode) a).desc);
            else if (a instanceof LdcInsnNode) sb.append(((LdcInsnNode) a).cst.getClass().getName() + ":" + ((LdcInsnNode) a).cst);
            else if (a instanceof IntInsnNode) sb.append(((IntInsnNode) a).operand);
            else if (a instanceof VarInsnNode) sb.append(((VarInsnNode) a).var);
            else if (a instanceof IincInsnNode) sb.append(((IincInsnNode) a).var + "," + ((IincInsnNode) a).incr);
            else if (a instanceof JumpInsnNode) sb.append(idx.get(((JumpInsnNode) a).label));
            else if (a instanceof MultiANewArrayInsnNode) sb.append(((MultiANewArrayInsnNode) a).desc + ((MultiANewArrayInsnNode) a).dims);
            else if (a instanceof TableSwitchInsnNode) { TableSwitchInsnNode x = (TableSwitchInsnNode) a; sb.append(x.min + "," + x.max + "," + idx.get(x.dflt)); for (Object l : x.labels) sb.append("," + idx.get((LabelNode) l)); }
            else if (a instanceof LookupSwitchInsnNode) { LookupSwitchInsnNode x = (LookupSwitchInsnNode) a; sb.append(x.keys + "," + idx.get(x.dflt)); for (Object l : x.labels) sb.append("," + idx.get((LabelNode) l)); }
            else if (a instanceof LabelNode) sb.append("L" + idx.get((LabelNode) a));
            sb.append('\n');
        }
        for (Object o : m.tryCatchBlocks) { TryCatchBlockNode x = (TryCatchBlockNode) o; sb.append("TC " + idx.get(x.start) + "," + idx.get(x.end) + "," + idx.get(x.handler) + "," + x.type + "\n"); }
        return sb.toString();
    }

    static void selfCheck(String name, byte[] oem, byte[] out, Set<String> expected) {
        ClassNode a = new ClassNode(), b = new ClassNode();
        new ClassReader(oem).accept(a, 0);
        new ClassReader(out).accept(b, 0);
        if (a.version != b.version || a.access != b.access || !a.name.equals(b.name) || !String.valueOf(a.superName).equals(String.valueOf(b.superName)) || !a.interfaces.equals(b.interfaces))
            fail("SELFCHECK class header differs " + name);
        if (a.fields.size() != b.fields.size() || a.methods.size() != b.methods.size()) fail("SELFCHECK member count differs " + name);
        Set<String> changed = new TreeSet<String>();
        for (int i = 0; i < a.fields.size(); i++) {
            FieldNode f = (FieldNode) a.fields.get(i), g = (FieldNode) b.fields.get(i);
            if (!(f.name + f.desc + f.access + f.value).equals(g.name + g.desc + g.access + g.value)) fail("SELFCHECK field differs " + name + "." + f.name);
        }
        for (int i = 0; i < a.methods.size(); i++) {
            MethodNode m = (MethodNode) a.methods.get(i), n = (MethodNode) b.methods.get(i);
            if (!m.name.equals(n.name) || !m.desc.equals(n.desc)) fail("SELFCHECK method order differs " + name);
            if (!sig(m).equals(sig(n))) changed.add(m.name);
        }
        if (!changed.equals(expected)) fail("SELFCHECK changed methods " + changed + " expected " + expected + " in " + name);
        System.out.println("SELFCHECK " + name + " changed=" + changed + " all other methods and members identical");
    }

    static Set<String> exp(String... s) { return new TreeSet<String>(Arrays.asList(s)); }


    // Most20FPS: ChangeDataRateSequence._stepChangeDataRate() requests data rate "10" -> "20" (the whole patch).
    static final String M20 = "de/vw/mib/asl/internal/mostkombi/streamsink/usecases/ChangeDataRateSequence";
    static void most20(ClassNode cn) {
        MethodNode m = method(cn, "_stepChangeDataRate", "()V");
        int n = 0;
        for (AbstractInsnNode a : m.instructions.toArray())
            if (a.getOpcode() == Opcodes.BIPUSH && ((IntInsnNode) a).operand == 10) { ((IntInsnNode) a).operand = 20; n++; }
        if (n != 1) fail("MOST20 bipush 10 expected 1 got " + n);
        ok("MOST20_DATA_RATE_20", n);
    }

    static void patchOne(ZipFile z, String name, String outDir) throws Exception {
        ZipEntry e = z.getEntry(name + ".class");
        if (e == null) fail("OEM class missing " + name);
        byte[] b;
        try (InputStream in = z.getInputStream(e)) { b = in.readAllBytes(); }
        ClassNode cn = new ClassNode();
        new ClassReader(b).accept(cn, 0);
        most20(cn);
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(w);
        byte[] outb = w.toByteArray();
        selfCheck(name, b, outb, exp("_stepChangeDataRate"));
        File f = new File(outDir, name + ".class");
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(outb); }
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 2 || a.length > 3) { System.err.println("usage: OemAsmPatch OEM_JAR OUT_DIR [most20]"); System.exit(2); }
        ZipFile z = new ZipFile(a[0]);
        if (a.length == 3) {
            if (!a[2].equals("most20")) { System.err.println("unknown set " + a[2]); System.exit(2); }
            patchOne(z, M20, a[1]);
            System.out.println("OEM_ASM_PATCH_PASS");
            return;
        }
        for (String name : CLASSES) {
            ZipEntry e = z.getEntry(name + ".class");
            if (e == null) fail("OEM class missing " + name);
            byte[] b;
            try (InputStream in = z.getInputStream(e)) { b = in.readAllBytes(); }
            ClassNode cn = new ClassNode();
            new ClassReader(b).accept(cn, 0);
            System.out.println("CLASS " + name + " major=" + (cn.version & 0xffff));
            if (name.equals(WLAN)) wlan(cn);
            else if (name.equals(NET)) networking(cn);
            else if (name.equals(DISP)) dispatcher(cn);
            else if (name.equals(SETTER)) setter(cn);
            else if (name.equals(BIND)) binding(cn);
            else support(cn);
            ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(w);
            byte[] outb = w.toByteArray();
            Set<String> e2 = name.equals(WLAN) ? exp("dsiWLANUpdateRole") : name.equals(NET) ? exp("dsiDataConfigurationUpdateDataRequest")
                : name.equals(DISP) ? exp("onSystemEvent") : name.equals(SETTER) ? exp("setCarPlayConnected", "setAndroidAutoConnected")
                : name.equals(BIND) ? exp("createNewMobileBatteryLevelStage") : exp("TODO");
            if (name.equals(SUPPORT)) e2 = supportChanged;
            selfCheck(name, b, outb, e2);
            File f = new File(a[1], name + ".class");
            f.getParentFile().mkdirs();
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(outb); }
        }
        System.out.println("OEM_ASM_PATCH_PASS");
    }
}
