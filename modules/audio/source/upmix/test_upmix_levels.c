/* UpMix host test: runtime level switch, passthrough on OFF, Type-100 claim with SAD mask 0xFC, process guard.
 * The NVIDIA native API is mocked (no QNX).  Mode via argv[1]: "dio" (pretend dio_manager) or "foreign". */
#define ENABLE_LOGGING 1
#define ENABLE_STATE_TRACE 0
#include <assert.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <stdio.h>
#include <dirent.h>
#include <pthread.h>
#include <unistd.h>
#include <fcntl.h>
static void *test_dlsym(void *, const char *);
#define dlsym test_dlsym
#define SPA_UPMIX_MENU_FILE "/tmp/mhi2_audio_menu_test.conf"
#include GENERATED_HOOK_C
#undef dlsym
#include <stdarg.h>
static unsigned log_calls;
void log_write(log_level_t level,const char *module,const char *fmt,...){(void)level;(void)module;(void)fmt;++log_calls;}
bool log_verbose(void){return false;}
const char *ap_status(int s){(void)s;return "";}
const spa_apac_codec_api_t *spa_apac_runtime_load(const char **path){(void)path;return 0;}
static void *test_dlsym(void *scope,const char *name){(void)scope;(void)name;return 0;}

static unsigned nv_opens,nv_closes,nv_cfg,nv_meta_calls,nv_writes,nv_6ch_writes,nv_2ch_writes;
static char real_token;
static unsigned last_cfg[3],last_meta_out[2];static unsigned char last_sad[20];
static unsigned long long surr_energy;
static int nv_open(void **h,const char *n){(void)n;*h=&real_token;++nv_opens;return 0;}
static int nv_config(void *h,const void *v){assert(h);memcpy(last_cfg,v,12);++nv_cfg;return 0;}
static int nv_meta(void *h,const void *s,unsigned *m){assert(h&&s);memcpy(last_sad,s,20);
 ++nv_meta_calls;m[0]=0x20;m[1]=0xC0;memcpy(last_meta_out,m,8);return 0;}
static int nv_write(void *h,const void *v,unsigned bytes,const unsigned *m,unsigned t){
 assert(h&&v);(void)m;(void)t;++nv_writes;
 if(bytes%12==0&&last_cfg[2]==6){++nv_6ch_writes;const int16_t *p=v;for(unsigned i=0;i<bytes/2;i++)if(i%6>=2)surr_energy+=(unsigned)(p[i]<0?-p[i]:p[i]);}
 else ++nv_2ch_writes;
 return 0;}
static int nv_close(void *h){assert(h);++nv_closes;return 0;}
static void set_level(const char *s){FILE *f=fopen("/tmp/mhi2_audio_level","w");assert(f);fputs(s,f);fclose(f);}
static void del_level(void){unlink("/tmp/mhi2_audio_level");unlink(SPA_UPMIX_MENU_FILE);}
static void set_menu(const char *s){FILE *f=fopen(SPA_UPMIX_MENU_FILE,"w");assert(f);fputs(s,f);fclose(f);}
static void del_override(void){unlink("/tmp/mhi2_audio_level");}
static unsigned threads(void){unsigned n=0;DIR *d=opendir("/proc/self/task");struct dirent *e;while(d&&(e=readdir(d)))if(e->d_name[0]!='.')++n;if(d)closedir(d);return n;}
#define CHECK(c) do{if(!(c)){printf("UPMIX TEST FAIL line %d: %s\n",__LINE__,#c);return 1;}}while(0)
static void feed(void *h,unsigned periods,unsigned *meta){
 static int16_t t[768*2];
 for(unsigned n=0;n<periods;n++){for(unsigned f=0;f<768;f++){double x=(double)(n*768+f)/48000.0;t[f*2]=(int16_t)(8000*sin(6.2831853*440*x));t[f*2+1]=(int16_t)(8000*sin(6.2831853*660*x+0.7));}
  assert(!nvaudio_pcm_write(h,t,sizeof(t),meta,20));}
}
extern char *__progname;
int main(int argc,char **argv){
 int foreign=argc>1&&!strcmp(argv[1],"foreign");
 struct mhi2_nv_api api={nv_open,nv_config,nv_meta,nv_write,nv_close};
 spa_nv_shim_set_api(&api);
 if(!foreign)__progname="dio_manager";
 del_level();
 unsigned thr0=threads();
 /* ---- process guard: lazy framework entry ---- */
 (void)hook_framework_init();
 if(foreign){
  CHECK(log_calls==0);                 /* audio_init did not run: no log, no thread, no file */
  CHECK(threads()==thr0);
  set_level("normal");
  void *h=0;unsigned info[3]={48000,2,2};unsigned meta[2];
  CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));
  CHECK(h==&real_token);               /* foreign process: never claimed, even with level=normal */
  CHECK(!nvaudio_set_pcm_info(h,info));CHECK(last_cfg[2]==2);
  CHECK(!nvaudio_create_metadata(h,"\0\2\0\1\20\20",meta));CHECK(meta[1]==0xC0);
  feed(h,4,meta);CHECK(nv_6ch_writes==0&&nv_2ch_writes==4);
  CHECK(!nvaudio_pcm_close(h));CHECK(threads()==thr0&&log_calls==0);
  del_level();
  printf("UpMix foreign-process guard: no log, no thread, no claim PASS\n");return 0;
 }
 CHECK(log_calls>0);                   /* in dio_manager the module arms once */
 unsigned meta[2],info[3]={48000,2,2};const unsigned char sad2[20]={0,2,0,1,16,16};
 void *h=0;
 /* ---- 1. level file missing / invalid / off => exact stock passthrough ---- */
 const char *offs[]={0,"off","","garbage","5","0","INTENSE2","normal2"};
 for(unsigned k=0;k<sizeof(offs)/sizeof(offs[0]);k++){
  if(offs[k])set_level(offs[k]);else del_level();
  nv_opens=nv_closes=nv_cfg=nv_meta_calls=nv_writes=nv_6ch_writes=nv_2ch_writes=0;h=0;memset(last_cfg,0,12);
  CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));
  CHECK(h==&real_token);               /* real handle: every later call is the untouched stock path */
  CHECK(!nvaudio_set_pcm_info(h,info));CHECK(last_cfg[0]==48000&&last_cfg[1]==2&&last_cfg[2]==2);
  CHECK(!nvaudio_create_metadata(h,sad2,meta));CHECK(meta[0]==0x20&&meta[1]==0xC0); /* stock mask 0xC0 untouched */
  feed(h,4,meta);CHECK(nv_6ch_writes==0&&nv_2ch_writes==4);
  CHECK(!nvaudio_pcm_close(h));CHECK(nv_opens==1&&nv_closes==1);
 }
 printf("UpMix level OFF/missing/invalid: stock passthrough (2ch, mask 0xC0) PASS\n");
 /* ---- 2. other device never claimed ---- */
 set_level("normal");nv_opens=nv_closes=0;h=0;
 CHECK(!nvaudio_pcm_open(&h,"MPL9"));CHECK(h==&real_token);CHECK(!nvaudio_pcm_close(h));
 /* ---- 3. normal: claim, 6ch, SAD mask 252 (0xFC), surround energy ---- */
 const char *ons[]={"normal","NORMAL\n","intense","Intense \r\n"};
 for(unsigned k=0;k<4;k++){
  assert(spa_stock_main_audio_begin((void *)0x1234,SPA_DIO_AUDIO_TYPE_MEDIA,"prepare")==1); /* stock AudioStreamPrepare precedes the device open */
  set_level(ons[k]);nv_opens=nv_closes=nv_cfg=nv_meta_calls=nv_writes=nv_6ch_writes=nv_2ch_writes=0;surr_energy=0;memset(last_sad,0,sizeof last_sad);h=0;
  CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));
  CHECK(h!=&real_token);               /* claimed token */
  CHECK(!nvaudio_set_pcm_info(h,info));
  CHECK(!nvaudio_create_metadata(h,sad2,meta));
  CHECK(spa_upmix_level==((k<2)?SPA_UPMIX_LEVEL_NORMAL:SPA_UPMIX_LEVEL_FULL));
  feed(h,60,meta);
  if(!(nv_6ch_writes>0&&nv_2ch_writes==0))printf("DBG opens=%u cfg=%u meta=%u writes=%u 6ch=%u 2ch=%u cfg=%u/%u/%u\n",nv_opens,nv_cfg,nv_meta_calls,nv_writes,nv_6ch_writes,nv_2ch_writes,last_cfg[0],last_cfg[1],last_cfg[2]);
  CHECK(nv_6ch_writes>0&&nv_2ch_writes==0);
  CHECK(nv_cfg>=1&&last_cfg[0]==48000&&last_cfg[2]==6);
  CHECK(nv_meta_calls>=1&&(last_sad[1]&0xff)==252); /* SAD mask byte 0xFC from the sink metadata */
  CHECK(surr_energy>0);
  spa_stock_main_audio_end((void *)0x1234,"stop_done");
  CHECK(!nvaudio_pcm_close(h));CHECK(nv_opens==nv_closes);
  printf("UpMix level %-8s -> level=%d, 6ch writes=%u, SAD[1]=%u, surround energy=%llu PASS\n",k%2?"(var)":ons[k],spa_upmix_level,nv_6ch_writes,last_sad[1]&0xff,surr_energy);
 }
 /* ---- 4. mid-stream: off -> normal on an OPEN stock stream changes nothing until the next open ---- */
 set_level("off");nv_opens=nv_closes=nv_6ch_writes=nv_2ch_writes=0;h=0;
 CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));CHECK(h==&real_token);CHECK(!nvaudio_set_pcm_info(h,info));CHECK(!nvaudio_create_metadata(h,sad2,meta));
 feed(h,4,meta);set_level("normal");usleep(1300000);feed(h,8,meta);
 CHECK(h==&real_token&&nv_6ch_writes==0&&nv_2ch_writes==12);   /* still stock stereo: no half-switched stream */
 CHECK(!nvaudio_pcm_close(h));
 assert(spa_stock_main_audio_begin((void *)0x1234,SPA_DIO_AUDIO_TYPE_MEDIA,"prepare")==1);
 h=0;nv_6ch_writes=0;CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));CHECK(h!=&real_token); /* next stream start picks it up */
 CHECK(!nvaudio_set_pcm_info(h,info));CHECK(!nvaudio_create_metadata(h,sad2,meta));
 /* ---- 5. mid-stream: normal -> off on a CLAIMED stream fades smoothly, stays 6ch, no crash, closes clean ---- */
 feed(h,10,meta);set_level("off");usleep(1300000);
 {unsigned long long e0=surr_energy;surr_energy=0;feed(h,200,meta);(void)e0;}
 CHECK(nv_6ch_writes>0&&nv_2ch_writes==12);CHECK(surr_energy<1000000ull);   /* settled to front-only after the fade-out */
 spa_stock_main_audio_end((void *)0x1234,"stop_done");
 CHECK(!nvaudio_pcm_close(h));CHECK(nv_opens==nv_closes);
 printf("UpMix mid-stream: off->normal waits for next open; normal->off fades, 6ch device stays valid PASS\n");
 /* ---- 6. durable menu file (MIBR_AUDIO_UPMIX/1, value=...) and its precedence against the /tmp override ---- */
 {
  struct {const char *file;const char *over;int claimed;const char *what;} mc[]={
   {"MIBR_AUDIO_UPMIX/1\nrevision=3\nvalue=normal\n",0,1,"menu normal"},
   {"MIBR_AUDIO_UPMIX/1\nrevision=4\nvalue=intense\n",0,1,"menu intense"},
   {"MIBR_AUDIO_UPMIX/1\nrevision=5\nvalue=off\n",0,0,"menu off"},
   {"MIBR_AUDIO_UPMIX/1\nvalue=loud\n",0,0,"menu invalid value"},
   {"MIBR_AUDIO_UPMIX/1\nrevision=2\n",0,0,"menu without value line"},
   {"value=normal\n","off",0,"/tmp override off beats menu normal"},
   {"value=off\n","normal",1,"/tmp override normal beats menu off"},
   {"value=normal\n","garbage",1,"invalid /tmp override falls back to the menu"}};
  for(unsigned k=0;k<sizeof(mc)/sizeof(mc[0]);k++){
   del_level();set_menu(mc[k].file);if(mc[k].over)set_level(mc[k].over);
   assert(spa_stock_main_audio_begin((void *)0x1234,SPA_DIO_AUDIO_TYPE_MEDIA,"prepare")==1);
   nv_opens=nv_closes=0;h=0;
   CHECK(!nvaudio_pcm_open(&h,SPA_NV_STOCK_DEVICE));
   CHECK((h!=&real_token)==mc[k].claimed);
   if(mc[k].claimed){CHECK(!nvaudio_set_pcm_info(h,info));CHECK(!nvaudio_create_metadata(h,sad2,meta));}
   spa_stock_main_audio_end((void *)0x1234,"stop_done");
   CHECK(!nvaudio_pcm_close(h));CHECK(nv_opens==nv_closes);
   printf("UpMix source: %-44s -> %s PASS\n",mc[k].what,mc[k].claimed?"claimed":"stock");
  }
 }
 (void)del_override;
 del_level();
 printf("UPMIX HOST TEST PASS\n");return 0;
}
