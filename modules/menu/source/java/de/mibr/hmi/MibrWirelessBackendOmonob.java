package de.mibr.hmi;

import java.lang.reflect.Method;

/**
 * Adapter for the "omonob" backend: the only place of the menu that knows the Omonob HMI classes
 * (org.omonob.phone.*). They are used by reflection, and only when the classes are loaded in this HMI process;
 * without them {@link #ready()} is false and nothing else happens.
 *
 * Used API (all public): PhoneConnectionSettings.systemStore(), read() -> State, State.enabled(int),
 * set(int,boolean) -> State, the int constants CARPLAY_CONNECTION and CARPLAY_MEMORY, and
 * PhoneConnectionRuntime.explicitDisconnect(). The settings file format is never touched here. set() is called without
 * PhoneConnectionRuntime.preferencesChanged(): that call would also toggle the backend's btwcp_off flag and send "bye"
 * to the receiver, which the module's own flag handling must not have (the next session simply reads the store).
 * Not offered: forgetting a phone (no such API), so "forget" is not a capability of this backend.
 */
final class MibrWirelessBackendOmonob implements MibrWirelessBackend {
    static final String SETTINGS="org.omonob.phone.PhoneConnectionSettings",RUNTIME="org.omonob.phone.PhoneConnectionRuntime";
    private static final long CACHE_MS=1500L,RETRY_MS=5000L;
    private Class settings,runtime;
    private Object store;
    private long failedAt=-1L,readAt=-1L;
    private boolean autoValue,memoryValue;
    private int autoIndex=0,memoryIndex=1;

    private static Class load(String name){
        try{return Class.forName(name);}catch(Throwable t){return null;}
    }
    private synchronized boolean bind(){
        if(store!=null)return true;
        long now=System.currentTimeMillis();
        if(failedAt>=0L&&now-failedAt>=0L&&now-failedAt<RETRY_MS)return false;
        try{
            Class s=load(SETTINGS),r=load(RUNTIME);
            if(s==null||r==null){failedAt=now;return false;}
            Object st=s.getMethod("systemStore",(Class[])null).invoke(null,(Object[])null);
            autoIndex=s.getField("CARPLAY_CONNECTION").getInt(null);
            memoryIndex=s.getField("CARPLAY_MEMORY").getInt(null);
            settings=s;runtime=r;store=st;failedAt=-1L;
            return true;
        }catch(Throwable t){
            failedAt=now;store=null;
            return false;
        }
    }
    private synchronized boolean refresh(){
        if(!bind())return false;
        long now=System.currentTimeMillis();
        if(readAt>=0L&&now-readAt>=0L&&now-readAt<CACHE_MS)return true;
        try{
            Object state=store.getClass().getMethod("read",(Class[])null).invoke(store,(Object[])null);
            Method enabled=state.getClass().getMethod("enabled",new Class[]{Integer.TYPE});
            autoValue=((Boolean)enabled.invoke(state,new Object[]{new Integer(autoIndex)})).booleanValue();
            memoryValue=((Boolean)enabled.invoke(state,new Object[]{new Integer(memoryIndex)})).booleanValue();
            readAt=now;
            return true;
        }catch(Throwable t){
            readAt=-1L;
            return false;
        }
    }
    private synchronized boolean write(int index,boolean on){
        if(!bind())return false;
        try{
            store.getClass().getMethod("set",new Class[]{Integer.TYPE,Boolean.TYPE})
                .invoke(store,new Object[]{new Integer(index),on?Boolean.TRUE:Boolean.FALSE});
            readAt=-1L;
            return true;
        }catch(Throwable t){
            return false;
        }
    }
    public boolean ready(){return refresh();}
    public boolean autoConnect(){return refresh()&&autoValue;}
    public boolean rememberPhone(){return refresh()&&memoryValue;}
    public boolean setAutoConnect(boolean on){return write(autoIndex,on);}
    public boolean setRememberPhone(boolean on){return write(memoryIndex,on);}
    public boolean disconnect(){
        if(!bind())return false;
        try{
            runtime.getMethod("explicitDisconnect",(Class[])null).invoke(null,(Object[])null);
            return true;
        }catch(Throwable t){
            return false;
        }
    }
}
