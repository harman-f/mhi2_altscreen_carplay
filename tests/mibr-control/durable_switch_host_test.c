#define _POSIX_C_SOURCE 200809L
#include "mibr_durable_switch.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <sys/stat.h>
static int granted(void *x){(void)x;return 0;}
static int restored(void *x){(void)x;return 0;}

static void write_profile(const char *ppath,const char *body){
    char buf[4096];FILE *f;
    snprintf(buf,sizeof(buf),"%scrc32=%08x\n",body,(unsigned)mibr_view_profile_crc32(body,strlen(body)));
    f=fopen(ppath,"w");assert(f);fputs(buf,f);fclose(f);
}
static void read_all(const char *p,char *buf,size_t cap){
    FILE *f=fopen(p,"r");size_t n;assert(f);n=fread(buf,1,cap-1,f);fclose(f);buf[n]=0;
}
/* Profile-backed switch: one shared MIBR_NAV_VIEW_PROFILES/3 file, legacy file only as migration source. */
static void profile_one(const struct mibr_switch_def *def,const char *path,const char *a,const char *b){
    char ppath[600],lgood[620],raw[4096],error[80],legacy[96];
    struct mibr_switch state,after;
    struct mibr_switch_guard guard={granted,restored,NULL};
    FILE *f;
    snprintf(ppath,sizeof(ppath),"%s.profile",path);
    /* migration: a legacy value is reported until the first SET */
    snprintf(legacy,sizeof(legacy),"%s\nrevision=7\nvalue=%s\n",def->magic,a);
    f=fopen(path,"w");assert(f);fputs(legacy,f);fclose(f);
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error)));
    assert(state.stored&&state.revision==7&&!strcmp(state.value,a));
    assert(!mibr_switch_set(def,path,&state,b,7,&guard,error,sizeof(error)));
    assert(!mibr_switch_load(def,path,&after,error,sizeof(error)));
    assert(after.stored&&after.revision==8&&!strcmp(after.value,b));
    read_all(ppath,raw,sizeof(raw));
    assert(!strncmp(raw,"MIBR_NAV_VIEW_PROFILES/3\nversion=3\n",35)&&strstr(raw,"\nunit.revision=8\n")&&strstr(raw,"\ncrc32="));
    /* the legacy file is never written again */
    read_all(path,raw,sizeof(raw));assert(!strcmp(raw,legacy));
    assert(!unlink(path));
    /* stale revision and invalid value refused; same value is a no-op */
    assert(mibr_switch_set(def,path,&state,a,7,&guard,error,sizeof(error))!=0);
    assert(mibr_switch_set(def,path,&after,"maybe",8,&guard,error,sizeof(error))!=0);
    assert(mibr_switch_set(def,path,&after,b,8,&guard,error,sizeof(error))==1);
    /* configurator keys the unit does not know survive a SET byte for byte */
    read_all(ppath,raw,sizeof(raw));
    *strstr(raw,"crc32=")=0;
    strcat(raw,"view.center.native.tube=on\nview.center.geometry.zoom=70\n");
    write_profile(ppath,raw);
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&state.revision==8&&!strcmp(state.value,b));
    assert(!mibr_switch_set(def,path,&state,a,8,&guard,error,sizeof(error)));
    read_all(ppath,raw,sizeof(raw));
    assert(strstr(raw,"\nview.center.native.tube=on\nview.center.geometry.zoom=70\n")&&strstr(raw,"\nunit.revision=9\n"));
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&!strcmp(state.value,a));
    /* .lastgood = the previous valid file (revision 8); a damaged main file falls back to it, and the next SET
     * rebuilds the main file from it without touching the backup */
    snprintf(lgood,sizeof(lgood),"%s.lastgood",ppath);
    read_all(lgood,raw,sizeof(raw));
    assert(strstr(raw,"\nunit.revision=8\n")&&strstr(raw,"\nview.center.native.tube=on\n"));
    f=fopen(ppath,"w");assert(f);fputs("MIBR_NAV_VIEW_PROFILES/3\nversion=3\ncrc32=00000000\n",f);fclose(f);
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&state.revision==8&&!strcmp(state.value,b));
    assert(!mibr_switch_set(def,path,&state,a,8,&guard,error,sizeof(error)));
    read_all(ppath,raw,sizeof(raw));
    assert(strstr(raw,"\nunit.revision=9\n")&&strstr(raw,"\nview.center.native.tube=on\n"));
    read_all(lgood,raw,sizeof(raw));assert(strstr(raw,"\nunit.revision=8\n"));
    assert(!unlink(lgood));
    /* a configurator file without unit.revision is revision 0; a missing key means the default */
    write_profile(ppath,"MIBR_NAV_VIEW_PROFILES/3\nversion=3\nbrand=skoda\n");
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&state.revision==0&&!state.stored&&!strcmp(state.value,b));
    /* damaged crc, duplicate key or foreign magic: not taken */
    f=fopen(ppath,"w");assert(f);fputs("MIBR_NAV_VIEW_PROFILES/3\nversion=3\ncrc32=00000000\n",f);fclose(f);
    assert(mibr_switch_load(def,path,&state,error,sizeof(error))!=0);
    write_profile(ppath,"MIBR_NAV_VIEW_PROFILES/3\nversion=3\nversion=3\n");
    assert(mibr_switch_load(def,path,&state,error,sizeof(error))!=0);
    write_profile(ppath,"MIBR_NAV_VIEW_PROFILES/2\nversion=2\n");
    assert(mibr_switch_load(def,path,&state,error,sizeof(error))!=0);
    assert(!unlink(ppath));
    (void)unlink(lgood);
}
static void one(const struct mibr_switch_def *def){
    char dir[]="/tmp/mibr-switch-host-XXXXXX",expect[96],damaged[96],path[512],error[80];
    struct mibr_switch state,after;
    struct mibr_switch_guard guard={granted,restored,NULL};
    FILE *f;char raw[96];size_t n;
    assert(mkdtemp(dir)!=NULL);
    /* mirrored switches write a side file relative to the config tree (<root>/config/features/x.conf -> <root>/state or <root>/vehicle):
     * give them a private tree instead of letting the mirror escape into /tmp or / */
    int nested=!strcmp(def->capability,"google_earth_enabled")||!strcmp(def->capability,"vehicle_data");
    if(nested){
        char sub[560];
        assert(snprintf(sub,sizeof(sub),"%s/root",dir)>0&&!mkdir(sub,0755));
        assert(snprintf(sub,sizeof(sub),"%s/root/config",dir)>0&&!mkdir(sub,0755));
        assert(snprintf(sub,sizeof(sub),"%s/root/config/features",dir)>0&&!mkdir(sub,0755));
        assert(snprintf(path,sizeof(path),"%s/root/config/features/switch.conf",dir)>0);
    }else assert(snprintf(path,sizeof(path),"%s/switch.conf",dir)>0);
    /* a = a value other than the default, b = the default */
    char a[20]="10,58,100,100";const char *b=def->default_value;
    if(def->values){
        const char *at=def->values;
        size_t k=strcspn(at,"|");
        if(!strncmp(at,b,k)&&!b[k]){at+=k+1;k=strcspn(at,"|");}
        assert(k<sizeof(a));memcpy(a,at,k);a[k]=0;
    }
    assert(mibr_switch_valid(def,a)&&mibr_switch_valid(def,b)&&
           !mibr_switch_valid(def,"yes")&&!mibr_switch_valid(def,"")&&!mibr_switch_valid(def,"o"));
    /* missing file = default off */
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error)));
    assert(state.revision==0&&!state.stored&&!strcmp(state.value,b));
    if(mibr_switch_profile_backed(def)){profile_one(def,path,a,b);assert(!rmdir(dir));return;}
    assert(!mibr_switch_set(def,path,&state,a,0,&guard,error,sizeof(error)));
    assert(!mibr_switch_load(def,path,&after,error,sizeof(error)));
    assert(after.stored&&after.revision==1&&!strcmp(after.value,a));
    f=fopen(path,"r");assert(f);n=fread(raw,1,sizeof(raw)-1,f);fclose(f);raw[n]=0;
    snprintf(expect,sizeof(expect),"%s\nrevision=1\nvalue=%s\n",def->magic,a);
    assert(!strcmp(raw,expect));
    /* stale revision and invalid value refused */
    assert(mibr_switch_set(def,path,&state,b,0,&guard,error,sizeof(error))!=0);
    assert(mibr_switch_set(def,path,&after,"maybe",1,&guard,error,sizeof(error))!=0);
    assert(!mibr_switch_set(def,path,&after,b,1,&guard,error,sizeof(error)));
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error)));
    assert(state.revision==2&&!strcmp(state.value,b));
    assert(mibr_switch_set(def,path,&state,b,2,&guard,error,sizeof(error))==1);
    /* a foreign or damaged file is not taken as a value */
    f=fopen(path,"w");assert(f);snprintf(damaged,sizeof(damaged),"%s\nrevision=2\nvalue=onnnnnnnnn\n",def->magic);fputs(damaged,f);fclose(f);
    assert(mibr_switch_load(def,path,&state,error,sizeof(error))!=0);
    assert(!unlink(path));
    if(nested){char rm[600];snprintf(rm,sizeof(rm),"rm -rf '%s'",dir);assert(!system(rm));}
    else assert(!rmdir(dir));
}
/* vehicle data: an unchanged SET still brings both mode files in line (upgrade with mode files "off" and no switch file) */
static void vehicle_mirror(void){
    char dir[]="/tmp/mibr-vdata-host-XXXXXX",feat[300],veh[300],path[320],vd[340],vs[340],raw[64],error[80];
    const struct mibr_switch_def *def=mibr_switch_for_op("VEHICLE_DATA_SET",NULL);
    struct mibr_switch state,after;struct mibr_switch_guard guard={granted,restored,NULL};FILE *f;
    assert(def&&mkdtemp(dir)!=NULL);
    snprintf(feat,sizeof(feat),"%s/features",dir);snprintf(veh,sizeof(veh),"%s/vehicle",dir);
    snprintf(path,sizeof(path),"%s/vehicle-data.conf",feat);
    snprintf(vd,sizeof(vd),"%s/vdata.mode",veh);snprintf(vs,sizeof(vs),"%s/vstatus.mode",veh);
    assert(!mkdir(feat,0755)&&!mkdir(veh,0755));
    f=fopen(vd,"w");assert(f);fputs("off\n",f);fclose(f);
    f=fopen(vs,"w");assert(f);fputs("off\n",f);fclose(f);
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&!state.stored&&!strcmp(state.value,"on"));
    /* SET on = the default: reported unchanged (1), files reconciled, no switch file created */
    assert(mibr_switch_set(def,path,&state,"on",state.revision,&guard,error,sizeof(error))==1);
    read_all(vd,raw,sizeof(raw));assert(!strcmp(raw,"send\n"));
    read_all(vs,raw,sizeof(raw));assert(!strcmp(raw,"send\n"));
    assert(access(path,F_OK)!=0);
    /* stored off + one file out of step: SET off (unchanged) writes both off again */
    assert(!mibr_switch_set(def,path,&state,"off",0,&guard,error,sizeof(error)));
    assert(!mibr_switch_load(def,path,&after,error,sizeof(error))&&after.stored&&!strcmp(after.value,"off"));
    f=fopen(vs,"w");assert(f);fputs("send\n",f);fclose(f);
    assert(mibr_switch_set(def,path,&after,"off",after.revision,&guard,error,sizeof(error))==1);
    read_all(vd,raw,sizeof(raw));assert(!strcmp(raw,"off\n"));
    read_all(vs,raw,sizeof(raw));assert(!strcmp(raw,"off\n"));
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&state.revision==after.revision);
    assert(!unlink(path)&&!unlink(vd)&&!unlink(vs)&&!rmdir(feat)&&!rmdir(veh)&&!rmdir(dir));
}
/* google earth: on = state/google_earth_enabled exists, off = absent */
static void google_earth_mirror(void){
    char dir[]="/tmp/mibr-ge-host-XXXXXX",cfg[300],feat[340],st[300],path[400],flag[340],error[80];
    const struct mibr_switch_def *def=mibr_switch_for_op("GOOGLE_EARTH_SET",NULL);
    struct mibr_switch state;struct mibr_switch_guard guard={granted,restored,NULL};
    assert(def&&mkdtemp(dir)!=NULL);
    snprintf(cfg,sizeof(cfg),"%s/config",dir);snprintf(feat,sizeof(feat),"%s/features",cfg);snprintf(st,sizeof(st),"%s/state",dir);
    snprintf(path,sizeof(path),"%s/google-earth.conf",feat);snprintf(flag,sizeof(flag),"%s/google_earth_enabled",st);
    assert(!mkdir(cfg,0755)&&!mkdir(feat,0755));
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error))&&!strcmp(state.value,"off"));
    assert(!mibr_switch_set(def,path,&state,"on",state.revision,&guard,error,sizeof(error)));
    assert(access(flag,F_OK)==0);
    assert(!mibr_switch_load(def,path,&state,error,sizeof(error)));
    assert(!mibr_switch_set(def,path,&state,"off",state.revision,&guard,error,sizeof(error)));
    assert(access(flag,F_OK)!=0);
    unlink(path);rmdir(feat);rmdir(cfg);rmdir(st);rmdir(dir);
}
int main(void){
    unsigned i;
    int set=-1;
    mibr_switch_platform_path=NULL;
    vehicle_mirror();
    google_earth_mirror();
    for(i=0;i<MIBR_SWITCH_COUNT;i++)one(&mibr_switch_defs[i]);
    /* the file names and verbs the supervisor, the menu and earlier installs rely on */
    assert(!strcmp(mibr_switch_defs[0].magic,"MIBR_CARPLAY_NAV/1"));
    assert(!strcmp(mibr_switch_defs[0].path,"/mnt/app/root/mibr/config/navigation/carplay-nav.conf"));
    assert(!strcmp(mibr_switch_defs[1].magic,"MIBR_SD_LOG/1"));
    assert(!strcmp(mibr_switch_defs[1].path,"/mnt/app/root/mibr/config/features/sd-log.conf"));
    assert(mibr_switch_for_op("SD_LOG_SET",&set)==&mibr_switch_defs[1]&&set==1);
    assert(mibr_switch_for_op("CARPLAY_NAV_GET",&set)==&mibr_switch_defs[0]&&set==0);
    assert(mibr_switch_for_op("NOPE",&set)==NULL);
    assert(MIBR_SWITCH_COUNT==52u);
    assert(!strcmp(mibr_switch_defs[32].capability,"auxheater_plan")&&!strcmp(mibr_switch_defs[32].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[32].path,"/mnt/app/root/mibr/config/features/auxheater-plan.conf"));
    assert(mibr_switch_for_op("AUXHEATER_PLAN_SET",&set)==&mibr_switch_defs[32]&&set==1);
    assert(mibr_switch_for_op("AUXHEATER_PLAN_GET",&set)==&mibr_switch_defs[32]&&set==0);
    assert(!strcmp(mibr_switch_defs[51].capability,"auxheater_stop")&&!strcmp(mibr_switch_defs[51].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[51].path,"/mnt/app/root/mibr/config/features/auxheater-stop.conf"));
    assert(mibr_switch_for_op("AUXHEATER_STOP_SET",&set)==&mibr_switch_defs[51]&&set==1);
    assert(mibr_switch_for_op("AUXHEATER_STOP_GET",&set)==&mibr_switch_defs[51]&&set==0);
    assert(!strcmp(mibr_switch_defs[33].capability,"wireless_lteopen")&&!strcmp(mibr_switch_defs[33].default_value,"on"));
    assert(!strcmp(mibr_switch_defs[33].path,"/mnt/app/root/mibr/config/features/wireless-lteopen.conf"));
    assert(mibr_switch_for_op("WIRELESS_LTEOPEN_SET",&set)==&mibr_switch_defs[33]&&set==1);
    assert(mibr_switch_for_op("WIRELESS_LTEOPEN_GET",&set)==&mibr_switch_defs[33]&&set==0);
    assert(!strcmp(mibr_switch_defs[34].capability,"audio_upmix")&&!strcmp(mibr_switch_defs[34].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[34].path,"/mnt/app/root/mibr/config/features/audio-upmix.conf"));
    assert(mibr_switch_for_op("AUDIO_UPMIX_SET",&set)==&mibr_switch_defs[34]&&set==1);
    assert(mibr_switch_for_op("AUDIO_UPMIX_GET",&set)==&mibr_switch_defs[34]&&set==0);
    assert(!strcmp(mibr_switch_defs[35].capability,"cockpit_phone_mode")&&!strcmp(mibr_switch_defs[35].default_value,"vehicle"));
    assert(!strcmp(mibr_switch_defs[35].path,"/mnt/app/root/mibr/config/features/cockpit-phone.conf"));
    assert(mibr_switch_for_op("COCKPIT_PHONE_SET",&set)==&mibr_switch_defs[35]&&set==1);
    assert(mibr_switch_for_op("COCKPIT_PHONE_GET",&set)==&mibr_switch_defs[35]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[35],"carplay")&&!mibr_switch_valid(&mibr_switch_defs[35],"bogus"));
    assert(!strcmp(mibr_switch_defs[36].capability,"telemetry_traffic")&&!strcmp(mibr_switch_defs[36].default_value,"on"));
    assert(!strcmp(mibr_switch_defs[36].path,"/mnt/app/root/mibr/config/features/telemetry-traffic.conf"));
    assert(mibr_switch_for_op("TELEMETRY_TRAFFIC_SET",&set)==&mibr_switch_defs[36]&&set==1);
    assert(mibr_switch_for_op("TELEMETRY_TRAFFIC_GET",&set)==&mibr_switch_defs[36]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[36],"off")&&!mibr_switch_valid(&mibr_switch_defs[36],"bogus"));
    assert(!strcmp(mibr_switch_defs[37].capability,"telemetry_traffic_tfp")&&!strcmp(mibr_switch_defs[37].default_value,"on"));
    assert(!strcmp(mibr_switch_defs[37].path,"/mnt/app/root/mibr/config/features/telemetry-traffic-tfp.conf"));
    assert(mibr_switch_for_op("TELEMETRY_TRAFFIC_TFP_SET",&set)==&mibr_switch_defs[37]&&set==1);
    assert(mibr_switch_for_op("TELEMETRY_TRAFFIC_TFP_GET",&set)==&mibr_switch_defs[37]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[37],"off")&&!mibr_switch_valid(&mibr_switch_defs[37],"bogus"));
    assert(!strcmp(mibr_switch_defs[38].capability,"nav_fuelprices")&&!strcmp(mibr_switch_defs[38].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[38].path,"/mnt/app/root/mibr/config/features/nav-fuelprices.conf"));
    assert(mibr_switch_for_op("NAV_FUELPRICES_SET",&set)==&mibr_switch_defs[38]&&set==1);
    assert(mibr_switch_for_op("NAV_FUELPRICES_GET",&set)==&mibr_switch_defs[38]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[38],"off")&&!mibr_switch_valid(&mibr_switch_defs[38],"bogus"));
    assert(!strcmp(mibr_switch_defs[39].capability,"google_streetview")&&!strcmp(mibr_switch_defs[39].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[39].path,"/mnt/app/root/mibr/config/features/google-streetview.conf"));
    assert(mibr_switch_for_op("GOOGLE_STREETVIEW_SET",&set)==&mibr_switch_defs[39]&&set==1);
    assert(mibr_switch_for_op("GOOGLE_STREETVIEW_GET",&set)==&mibr_switch_defs[39]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[39],"off")&&!mibr_switch_valid(&mibr_switch_defs[39],"bogus"));
    assert(!strcmp(mibr_switch_defs[40].capability,"wireless_wlansim")&&!strcmp(mibr_switch_defs[40].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[40].path,"/mnt/app/root/mibr/config/features/wireless-wlansim.conf"));
    assert(mibr_switch_for_op("WIRELESS_WLANSIM_SET",&set)==&mibr_switch_defs[40]&&set==1);
    assert(mibr_switch_for_op("WIRELESS_WLANSIM_GET",&set)==&mibr_switch_defs[40]&&set==0);
    assert(!strcmp(mibr_switch_defs[31].capability,"google_earth_enabled")&&!strcmp(mibr_switch_defs[31].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[31].path,"/mnt/app/root/mibr/config/features/google-earth.conf"));
    assert(mibr_switch_for_op("GOOGLE_EARTH_SET",&set)==&mibr_switch_defs[31]&&set==1);
    assert(mibr_switch_for_op("GOOGLE_EARTH_GET",&set)==&mibr_switch_defs[31]&&set==0);
    assert(!strcmp(mibr_switch_defs[32].capability,"auxheater_plan")&&!strcmp(mibr_switch_defs[32].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[32].path,"/mnt/app/root/mibr/config/features/auxheater-plan.conf"));
    assert(mibr_switch_for_op("AUXHEATER_PLAN_SET",&set)==&mibr_switch_defs[32]&&set==1);
    assert(mibr_switch_valid(&mibr_switch_defs[32],"on")&&!mibr_switch_valid(&mibr_switch_defs[32],"lte_first"));
    assert(!strcmp(mibr_switch_defs[28].capability,"telemetry_ssh")&&!strcmp(mibr_switch_defs[28].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[28].path,"/mnt/app/root/mibr/config/features/telemetry-ssh.conf"));
    assert(mibr_switch_for_op("TELEMETRY_SSH_SET",&set)==&mibr_switch_defs[28]&&set==1);
    assert(!strcmp(mibr_switch_defs[29].capability,"telemetry_uplink")&&!strcmp(mibr_switch_defs[29].default_value,"lte_first"));
    assert(!strcmp(mibr_switch_defs[29].path,"/mnt/app/root/mibr/config/features/telemetry-uplink.conf"));
    assert(mibr_switch_for_op("TELEMETRY_UPLINK_GET",&set)==&mibr_switch_defs[29]&&set==0);
    assert(mibr_switch_valid(&mibr_switch_defs[29],"wlan_first")&&mibr_switch_valid(&mibr_switch_defs[29],"system"));
    assert(!mibr_switch_valid(&mibr_switch_defs[29],"lte")&&!mibr_switch_valid(&mibr_switch_defs[29],"on"));
    assert(!strcmp(mibr_switch_defs[27].magic,"MIBR_TELEMETRY/1")&&!strcmp(mibr_switch_defs[27].default_value,"off"));
    assert(!strcmp(mibr_switch_defs[27].path,"/mnt/app/root/mibr/config/features/telemetry.conf"));
    assert(!strcmp(mibr_switch_defs[27].capability,"telemetry_enabled"));
    assert(mibr_switch_for_op("TELEMETRY_SET",&set)==&mibr_switch_defs[27]&&set==1);
    assert(mibr_switch_for_op("TELEMETRY_GET",&set)==&mibr_switch_defs[27]&&set==0);
    assert(mibr_switch_for_op("AUDIO_UPMIX_SET",&set)&&set==1&&!strcmp(mibr_switch_for_op("AUDIO_UPMIX_GET",&set)->default_value,"off"));
    assert(!strcmp(mibr_switch_for_op("AUDIO_UPMIX_GET",&set)->path,"/mnt/app/root/mibr/config/features/audio-upmix.conf"));
    assert(mibr_switch_valid(mibr_switch_for_op("AUDIO_UPMIX_GET",&set),"intense")&&!mibr_switch_valid(mibr_switch_for_op("AUDIO_UPMIX_GET",&set),"loud"));
    assert(!strcmp(mibr_switch_defs[2].default_value,"dist"));
    assert(mibr_switch_valid(&mibr_switch_defs[2],"street")&&!mibr_switch_valid(&mibr_switch_defs[2],"both"));
    assert(!mibr_switch_valid(&mibr_switch_defs[0],"street"));
    {
        const struct mibr_switch_def *voll=mibr_switch_for_op("SAFE_VOLL_GET",&set);
        assert(voll&&voll->default_value&&mibr_switch_valid(voll,voll->default_value));
        assert(mibr_switch_valid(voll,"0,0,1010,376")&&mibr_switch_valid(voll,"910,316,100,60"));
        assert(!mibr_switch_valid(voll,"911,58,100,60")&&!mibr_switch_valid(voll,"0,317,100,60"));
        assert(!mibr_switch_valid(voll,"0,0,99,60")&&!mibr_switch_valid(voll,"0,0,100,59"));
        assert(!mibr_switch_valid(voll,"00,0,100,60")&&!mibr_switch_valid(voll,"0,0,100")&&
               !mibr_switch_valid(voll,"0,0,100,60,1")&&!mibr_switch_valid(voll,"-1,0,100,60"));
    }
    {
        char dir[]="/tmp/mibr-platform-host-XXXXXX",path[256],value[20];FILE *f;
        const struct mibr_switch_def *voll=mibr_switch_for_op("SAFE_VOLL_GET",&set);
        const struct mibr_switch_def *text=&mibr_switch_defs[2];
        assert(mkdtemp(dir));
        snprintf(path,sizeof(path),"%s/defaults.conf",dir);
        mibr_switch_platform_path=path;
        mibr_switch_default(voll,value,sizeof(value));
        assert(!strcmp(value,voll->default_value));
        f=fopen(path,"w");assert(f);
        fputs("# comment\nsafe_voll=10,50,900,200\nsafe_wide=0,0,5,5\nnav_line=street\nsd_log=maybe\n",f);fclose(f);
        mibr_switch_default(voll,value,sizeof(value));
        assert(!strcmp(value,"10,50,900,200"));
        mibr_switch_default(text,value,sizeof(value));
        assert(!strcmp(value,"street"));
        /* an invalid platform value means the compiled default */
        mibr_switch_default(mibr_switch_for_op("SAFE_WIDE_GET",&set),value,sizeof(value));
        assert(!strcmp(value,"200,58,590,248"));
        mibr_switch_default(&mibr_switch_defs[1],value,sizeof(value));
        assert(!strcmp(value,"off"));
        assert(!unlink(path));assert(!rmdir(dir));
        mibr_switch_platform_path=NULL;
    }
    /* beta10.3: nav_fuelprices keeps its fuel= and sort= lines (the real unit file), nothing else may follow the value */
    {
        const struct mibr_switch_def *fp=mibr_switch_for_op("NAV_FUELPRICES_GET",&set),*other=mibr_switch_for_op("SD_LOG_GET",&set);
        char dir[]="/tmp/mibr-fp-XXXXXX",path[200],raw[300],error[80];
        struct mibr_switch st,after;struct mibr_switch_guard guard={granted,restored,NULL};FILE *f;
        const char *bad[]={"MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nfuel=e95\n","MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nsort=far\n",
            "MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nsort=price\nfuel=e10\n","MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nbogus=1\n",
            "MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nfuel=e10\nsort=price\nbogus=1\n","MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nfuel=e10",NULL};
        int i;
        assert(fp&&other&&mkdtemp(dir));
        snprintf(path,sizeof(path),"%s/nav-fuelprices.conf",dir);
        f=fopen(path,"w");assert(f);fputs("MIBR_NAV_FUELPRICES/1\nrevision=3\nvalue=on\nfuel=e10\nsort=price\n",f);fclose(f);
        assert(!chmod(path,0644));
        assert(!mibr_switch_load(fp,path,&st,error,sizeof(error)));
        assert(st.stored&&st.revision==3&&!strcmp(st.value,"on")&&!strcmp(st.extra,"fuel=e10\nsort=price\n"));
        assert(!mibr_switch_set(fp,path,&st,"off",3,&guard,error,sizeof(error)));
        read_all(path,raw,sizeof(raw));
        assert(!strcmp(raw,"MIBR_NAV_FUELPRICES/1\nrevision=4\nvalue=off\nfuel=e10\nsort=price\n"));
        assert(!mibr_switch_load(fp,path,&after,error,sizeof(error))&&after.revision==4&&!strcmp(after.value,"off"));
        for(i=0;bad[i];i++){
            f=fopen(path,"w");assert(f);fputs(bad[i],f);fclose(f);
            assert(mibr_switch_load(fp,path,&st,error,sizeof(error))&&!strcmp(error,"INVALID_SWITCH_FILE"));
        }
        /* only nav_fuelprices may carry them */
        snprintf(raw,sizeof(raw),"%s\nrevision=1\nvalue=on\nfuel=e10\n",other->magic);
        f=fopen(path,"w");assert(f);fputs(raw,f);fclose(f);
        assert(mibr_switch_load(other,path,&st,error,sizeof(error))&&!strcmp(error,"INVALID_SWITCH_FILE"));
        /* a file without them is unchanged: no extra lines are invented */
        f=fopen(path,"w");assert(f);fputs("MIBR_NAV_FUELPRICES/1\nrevision=1\nvalue=on\n",f);fclose(f);
        assert(!mibr_switch_load(fp,path,&st,error,sizeof(error))&&!st.extra[0]);
        assert(!mibr_switch_set(fp,path,&st,"off",1,&guard,error,sizeof(error)));
        read_all(path,raw,sizeof(raw));assert(!strcmp(raw,"MIBR_NAV_FUELPRICES/1\nrevision=2\nvalue=off\n"));
        assert(!unlink(path));assert(!rmdir(dir));
    }
    puts("MIBR_DURABLE_SWITCH_HOST_PASS");
    return 0;
}
