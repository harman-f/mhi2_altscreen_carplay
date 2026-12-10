package de.mibr.hmi;

import de.vw.mib.bap.array.timer.Timer;
import de.vw.mib.bap.array.timer.TimerNotifier;
import de.vw.mib.bap.datatypes.BAPEntity;
import de.vw.mib.bap.functions.BAPFunctionListener;
import de.vw.mib.bap.functions.Property;
import de.vw.mib.bap.functions.PropertyListener;
import de.vw.mib.bap.mqbab2.common.api.carplay.CarPlayService;
import de.vw.mib.bap.mqbab2.common.api.carplay.CarPlayServiceListener;
import de.vw.mib.bap.mqbab2.common.api.stages.BAPStage;
import de.vw.mib.bap.mqbab2.common.api.stages.BAPStageInitializer;
import de.vw.mib.bap.mqbab2.common.api.stages.Function;
import de.vw.mib.bap.mqbab2.common.api.timer.TimerService;
import de.vw.mib.bap.mqbab2.generated.telephone.serializer.MobileBatteryLevel_Status;

/**
 * BAP telephone function MobileBatteryLevel (id 43) for the stock CarPlay telephone binding, which has none.
 * Same status layout as the stock MobileBatteryLevel stage; the value comes from MibrPhoneBattery. It is
 * recomputed on CarPlay device state updates (the same listener ids as the stock SignalQualityCarPlay) and on
 * a repeating timer, and sent only when the value changed. Created by the patched
 * TelephoneBindingFactoryCarPlay only while MibrPhoneBattery.enabled().
 */
public final class MibrCarPlayBatteryLevelStage
extends Function
implements Property,
CarPlayServiceListener,
TimerNotifier {
    private static final int FUNCTION_ID = 43;
    private static final int POLL_MS = 10000;
    private static final int[] CAR_PLAY_LISTENER_IDS = new int[]{-2147475647};
    private Timer timer;
    private boolean sentOnce;
    private int lastLevel;
    private boolean lastCritical;

    public BAPEntity init(BAPStageInitializer bAPStageInitializer) {
        this.getCarPlayService().addCarPlayServiceListener(this, CAR_PLAY_LISTENER_IDS);
        try {
            TimerService timerService = this.getTimerService();
            if (timerService != null) {
                this.timer = timerService.createTimer(this, POLL_MS);
                if (this.timer != null) {
                    this.timer.retrigger(new Integer(0));
                }
            }
        }
        catch (Throwable throwable) {
            this.timer = null;
        }
        return this.compute();
    }

    private MobileBatteryLevel_Status compute() {
        int level = MibrPhoneBattery.bapLevel();
        boolean critical = MibrPhoneBattery.critical();
        MobileBatteryLevel_Status status = (MobileBatteryLevel_Status)this.context.dequeueBAPEntity(this, MobileBatteryLevel_Status.class);
        status.chargeLevel_Mobile1 = level;
        status.warningLevel.mobile1ChargeLevelCritical = critical;
        status.chargeLevel_Mobile2 = 255;
        status.chargeLevel_Handset1 = 255;
        status.chargeLevel_Handset2 = 255;
        status.warningLevel.mobile2ChargeLevelCritical = false;
        status.warningLevel.handset1ChargeLevelCritical = false;
        status.warningLevel.handset2ChargeLevelCritical = false;
        this.lastLevel = level;
        this.lastCritical = critical;
        this.sentOnce = true;
        return status;
    }

    /** Recomputes and sends the status only if the level or the warning changed. */
    private void refresh() {
        try {
            int level = MibrPhoneBattery.bapLevel();
            boolean critical = MibrPhoneBattery.critical();
            if (this.sentOnce && level == this.lastLevel && critical == this.lastCritical) {
                return;
            }
            this.getDelegate().getPropertyListener(this).statusProperty(this.compute(), this);
        }
        catch (Throwable throwable) {
            // never disturb the stock BAP thread
        }
    }

    public void setFunctionData(BAPStage bAPStage, Object object) {
    }

    public int getFunctionId() {
        return FUNCTION_ID;
    }

    public void process(int n) {
        this.refresh();
    }

    public void getProperty(BAPEntity bAPEntity, PropertyListener propertyListener) {
        propertyListener.requestError(69, this);
    }

    public void requestAcknowledge() {
    }

    public void errorAcknowledge() {
    }

    public void initialize(boolean bl) {
    }

    public void uninitialize() {
        this.getCarPlayService().removeCarPlayServiceListener(this, CAR_PLAY_LISTENER_IDS);
        if (this.timer != null) {
            this.timer.stop();
            this.timer = null;
        }
    }

    public void indicationError(int n, BAPFunctionListener bAPFunctionListener) {
    }

    public void setGetProperty(BAPEntity bAPEntity, PropertyListener propertyListener) {
        propertyListener.requestError(69, this);
    }

    public void ackProperty(BAPEntity bAPEntity, PropertyListener propertyListener) {
        propertyListener.requestError(65, this);
    }

    public void processHMIEvent(int n) {
    }

    public void updateCarPlayData(CarPlayService carPlayService, int n) {
        this.refresh();
    }

    public void timerFired(Timer timer) {
        this.refresh();
        if (this.timer != null) {
            this.timer.retrigger(new Integer(0));
        }
    }

    /** Applied by the ASM patch in place of the stock null of TelephoneBindingFactoryCarPlay.createNewMobileBatteryLevelStage(). */
    public static BAPStage newLevelStage() {
        return MibrPhoneBattery.enabled() ? new MibrCarPlayBatteryLevelStage() : null;
    }
}
