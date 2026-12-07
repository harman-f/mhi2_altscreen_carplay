/* Wireless CarPlay paired source of the GEN2 stream-111 receiver (variant c, impl/bridge/ALT_WIRELESS_DESIGN.md).
 *
 * The real receiver thread (alt_receiver_thread / start_alt_receiver / stop_alt_receiver / gen2_wl_advert_allowed) runs against
 * a loopback socket. The hook's four mibr_wl_alt_* exports are mocked (dummy AEAD: tag = checksum over nonce, 128-byte header
 * and ciphertext; counter nonce starting at 0; wire body = ciphertext + 16-byte tag, as the hook's cp_screen_open expects).
 *
 * Covered:
 *  - paired source: config (clear), N encrypted frames, keepalive/ignore opcodes, plaintext length after open, header is the
 *    AAD, Annex-B output with SPS/PPS before the IDR, close on end of stream;
 *  - authentication failure ends the stream and closes the handle exactly once;
 *  - cable regression: without hook exports (and with a wired hook, abi -1) the legacy AES-CTR path is taken and the
 *    exports are never called, even if they exist while a master key was captured;
 *  - no master key and no usable exports: start fails exactly as before;
 *  - L4 advert gate truth table;
 *  - marker symbol. */
#define ALT111_GEN2_HOST_TEST 1
static char recovery_path[192];
#define ALT111_RECOVERY_PATH recovery_path
static char safe_path_fmt[160],platform_defaults_path[160];
#define MIBR_GEN2_SAFE_PATH_FMT safe_path_fmt
#define MIBR_GEN2_PLATFORM_DEFAULTS platform_defaults_path
#include "../modules/carplay/source/altscreen111-gen2/libaltscreen111_gen2.c"
#include <assert.h>
#include <arpa/inet.h>
#include <netinet/in.h>

static CFTypeRef test_retain(CFTypeRef object){return object;}
static void test_release(CFTypeRef object){(void)object;}

/* ---------------- mock hook exports ---------------- */
struct mock_handle { uint64_t nonce; int dead; };
static int mock_abi_value=1,mock_open_calls,mock_frame_calls,mock_close_calls,mock_open_fail;
static void *mock_last_session;static uint64_t mock_last_cid;
static uint8_t mock_first_hdr[128];static int mock_first_hdr_seen;
static uint32_t mock_plain_lens[16];static unsigned mock_plain_n;
static struct mock_handle mock_handle_storage;

static int mock_abi(void){return mock_abi_value;}
static int mock_open(void *session,uint64_t cid,void **handle)
{
    ++mock_open_calls;mock_last_session=session;mock_last_cid=cid;
    if(!handle)return -6705;
    *handle=NULL;
    if(mock_open_fail)return -6709;
    memset(&mock_handle_storage,0,sizeof(mock_handle_storage));
    *handle=&mock_handle_storage;
    return 0;
}
static void mock_tag(uint64_t nonce,const uint8_t hdr[128],const uint8_t *ct,size_t n,uint8_t tag[16])
{
    unsigned sum=(unsigned)nonce*131u+7u;
    for(unsigned i=0;i<128;++i)sum=sum*31u+hdr[i];
    for(size_t i=0;i<n;++i)sum=sum*31u+ct[i];
    for(unsigned i=0;i<16;++i)tag[i]=(uint8_t)(sum+i);
}
static int mock_frame(void *handle,const uint8_t hdr[128],uint8_t *body,uint32_t *len)
{
    struct mock_handle *h=handle;uint8_t want[16];uint32_t wire;
    ++mock_frame_calls;
    if(!h||h->dead||!hdr||!body||!len||*len<=16)return -6705;
    wire=(uint32_t)hdr[0]|(uint32_t)hdr[1]<<8|(uint32_t)hdr[2]<<16|(uint32_t)hdr[3]<<24;
    if(hdr[4]!=0||wire!=*len){h->dead=1;return -6705;}
    if(!mock_first_hdr_seen){memcpy(mock_first_hdr,hdr,128);mock_first_hdr_seen=1;}
    mock_tag(h->nonce,hdr,body,*len-16,want);
    if(memcmp(want,body+*len-16,16)){h->dead=1;return -6754;}
    for(uint32_t i=0;i<*len-16;++i)body[i]^=0x5a;
    ++h->nonce;*len-=16;
    if(mock_plain_n<16)mock_plain_lens[mock_plain_n++]=*len;
    return 0;
}
static void mock_close(void *handle){assert(handle==&mock_handle_storage);++mock_close_calls;}

/* ---------------- mock legacy AES-CTR (cable) ---------------- */
static int aes_init_calls,aes_update_calls,aes_final_calls;
static OSStatus mock_aes_init(void *ctx,const uint8_t key[16],const uint8_t iv[16])
{(void)iv;++aes_init_calls;memset(ctx,0,16);((uint8_t *)ctx)[0]=key[0];return 0;}
static OSStatus mock_aes_update(void *ctx,const void *in,size_t n,void *out)
{
    ++aes_update_calls;
    for(size_t i=0;i<n;++i)((uint8_t *)out)[i]=(uint8_t)(((const uint8_t *)in)[i]^((uint8_t *)ctx)[0]);
    return 0;
}
static void mock_aes_final(void *ctx){(void)ctx;++aes_final_calls;}
static void mock_derive(const void *master,size_t n,uint64_t cid,uint8_t key[16],uint8_t iv[16])
{(void)master;(void)n;(void)cid;memset(key,0x33,16);memset(iv,0x44,16);}

/* ---------------- loopback helpers ---------------- */
static int dial(int port)
{
    int fd=socket(AF_INET,SOCK_STREAM,0);struct sockaddr_in a;
    assert(fd>=0);
    memset(&a,0,sizeof(a));a.sin_family=AF_INET;a.sin_port=htons((uint16_t)port);a.sin_addr.s_addr=htonl(INADDR_LOOPBACK);
    assert(connect(fd,(struct sockaddr *)&a,sizeof(a))==0);
    return fd;
}
static void send_all(int fd,const void *p,size_t n)
{
    const uint8_t *b=p;
    while(n){ssize_t w=send(fd,b,n,0);assert(w>0);b+=w;n-=(size_t)w;}
}
static void make_header(uint8_t hdr[128],uint32_t body,uint8_t opcode)
{
    memset(hdr,0,128);
    hdr[0]=(uint8_t)body;hdr[1]=(uint8_t)(body>>8);hdr[2]=(uint8_t)(body>>16);hdr[3]=(uint8_t)(body>>24);
    hdr[4]=opcode;
}
static void send_packet(int fd,uint8_t opcode,const uint8_t *body,uint32_t n)
{
    uint8_t hdr[128];
    make_header(hdr,n,opcode);
    if(opcode==K_SCREEN_VIDEO_CONFIG){float w=1010.0f,h=376.0f;memcpy(hdr+16,&w,4);memcpy(hdr+20,&h,4);}
    send_all(fd,hdr,128);
    if(n)send_all(fd,body,n);
}
/* Frame as the wireless phone is hypothesised to send it: ciphertext || tag, wire length in the header, header is the AAD. */
static void send_sealed_frame(int fd,uint64_t nonce,const uint8_t *plain,uint32_t n,int corrupt_tag)
{
    uint8_t hdr[128],wire[256];
    make_header(hdr,n+16,K_SCREEN_VIDEO_FRAME);
    hdr[8]=(uint8_t)(nonce+1);                      /* some timestamp byte so every header differs */
    for(uint32_t i=0;i<n;++i)wire[i]=plain[i]^0x5a;
    mock_tag(nonce,hdr,wire,n,wire+n);
    if(corrupt_tag)wire[n]^=0xff;
    send_all(fd,hdr,128);send_all(fd,wire,n+16);
}
static uint64_t video_aus(void)
{
    uint64_t n;
    pthread_mutex_lock(&g2_core_lock);n=g2_video.source_aus;pthread_mutex_unlock(&g2_core_lock);
    return n;
}
static uint64_t aus_base;   /* the core counter survives stream restarts; count relative to receiver start */
static void wait_aus(uint64_t want)
{
    for(int i=0;i<400;++i){if(video_aus()-aus_base>=want)return;usleep(10000);}
    assert(!"timed out waiting for accepted access units");
}
static void wait_thread_end(void)
{
    for(int i=0;i<400;++i){
        int done;
        pthread_mutex_lock(&g_lock);done=(g_alt_listen<0);pthread_mutex_unlock(&g_lock);   /* closed by the worker at its end */
        if(done)return;
        usleep(10000);
    }
    assert(!"timed out waiting for the receiver thread to end");
}
static void reset_mocks(void)
{
    mock_abi_value=1;mock_open_calls=mock_frame_calls=mock_close_calls=0;mock_open_fail=0;
    mock_first_hdr_seen=0;mock_plain_n=0;aes_init_calls=aes_update_calls=aes_final_calls=0;
}
static void set_hook_exports(int present)
{
    g_wl_abi=present?mock_abi:NULL;g_wl_open=present?mock_open:NULL;
    g_wl_frame=present?mock_frame:NULL;g_wl_close=present?mock_close:NULL;
}
static const uint8_t avcc[]={1,0x42,0,31,0xff,0xe1,0,4,0x67,0x42,0,31,1,0,2,0x68,0xce};
static const uint8_t idr[]={0,0,0,2,0x65,0x88},pframe[]={0,0,0,3,0x41,0x9a,0x01};

static int begin_receiver(AirPlayReceiverSessionRef s,uint64_t cid)
{
    int port;
    g_alt_port=0;
    port=start_alt_receiver(s,cid);
    aus_base=video_aus();
    return port;
}
static void attach_consumer(void)
{
    pthread_mutex_lock(&g2_core_lock);
    assert(alt111_video_attach(&g2_video)==ALT111_OK);
    pthread_mutex_unlock(&g2_core_lock);
}

static void test_paired_stream(void)
{
    AirPlayReceiverSessionRef session=(void *)(uintptr_t)0x1234;
    uint8_t first_expected[]={0,0,0,1,0x67,0x42,0,31,0,0,0,1,0x68,0xce,0,0,0,1,0x65,0x88};
    struct alt111_output_ticket ticket;const uint8_t *bytes;size_t size;
    int port,fd;
    reset_mocks();set_hook_exports(1);g_master_valid=0;
    port=begin_receiver(session,42);
    assert(port>0);
    assert(mock_open_calls==1 && mock_last_session==session && mock_last_cid==42);
    assert(g_alt_paired==&mock_handle_storage && !g_alt_aes_valid && aes_init_calls==0);
    attach_consumer();
    fd=dial(port);
    send_packet(fd,K_SCREEN_VIDEO_CONFIG,avcc,sizeof(avcc));                   /* clear */
    send_packet(fd,K_SCREEN_KEEPALIVE,NULL,0);
    send_sealed_frame(fd,0,idr,sizeof(idr),0);                                 /* nonce 0 */
    send_packet(fd,K_SCREEN_IGNORE,(const uint8_t *)"ignored",7);
    send_sealed_frame(fd,1,pframe,sizeof(pframe),0);
    send_packet(fd,K_SCREEN_KEEPALIVE_BODY,(const uint8_t *)"ka",2);
    send_sealed_frame(fd,2,pframe,sizeof(pframe),0);
    wait_aus(3);
    assert(mock_frame_calls==3);
    /* Plaintext length (not wire length) reached the video core; the hook saw the wire length in the header. */
    assert(mock_plain_n==3 && mock_plain_lens[0]==sizeof(idr) && mock_plain_lens[1]==sizeof(pframe));
    assert(mock_first_hdr[0]==sizeof(idr)+16 && mock_first_hdr[4]==0);
    pthread_mutex_lock(&g2_core_lock);
    assert(alt111_video_peek(&g2_video,&bytes,&size,&ticket)==ALT111_OK);
    assert(size>=sizeof(first_expected) && !memcmp(bytes,first_expected,sizeof(first_expected)));  /* SPS/PPS before IDR */
    pthread_mutex_unlock(&g2_core_lock);
    close(fd);
    wait_thread_end();
    stop_alt_receiver();
    assert(mock_close_calls==1 && !g_alt_paired);
    puts("wireless paired source: config, AEAD frames, plaintext length, Annex-B with SPS/PPS, close PASS");
}

static void test_auth_failure_is_terminal(void)
{
    AirPlayReceiverSessionRef session=(void *)(uintptr_t)0x1234;
    int port,fd;
    reset_mocks();set_hook_exports(1);g_master_valid=0;
    port=begin_receiver(session,43);
    assert(port>0 && mock_open_calls==1);
    fd=dial(port);
    send_packet(fd,K_SCREEN_VIDEO_CONFIG,avcc,sizeof(avcc));
    send_sealed_frame(fd,0,idr,sizeof(idr),1);                                 /* bad tag */
    send_sealed_frame(fd,1,idr,sizeof(idr),0);                                 /* must never be consumed */
    wait_thread_end();
    assert(mock_frame_calls==1 && video_aus()==aus_base);
    stop_alt_receiver();
    assert(mock_close_calls==1 && !g_alt_paired);
    close(fd);
    /* A failed hook claim is fail-soft: no listener, no thread, nothing to close. */
    reset_mocks();mock_open_fail=1;
    assert(begin_receiver(session,44)==-1 && mock_open_calls==1 && !g_alt_paired && g_alt_listen<0);
    stop_alt_receiver();
    assert(mock_close_calls==0);
    puts("wireless paired source: authentication failure terminal, handle closed once, failed claim fail-soft PASS");
}

static void run_aes_stream(uint64_t cid)
{
    AirPlayReceiverSessionRef session=(void *)(uintptr_t)0x1234;
    uint8_t enc[sizeof(idr)],hdr[128];
    int port,fd;
    port=begin_receiver(session,cid);
    assert(port>0 && g_alt_aes_valid && !g_alt_paired && aes_init_calls==1);
    attach_consumer();
    fd=dial(port);
    send_packet(fd,K_SCREEN_VIDEO_CONFIG,avcc,sizeof(avcc));
    for(unsigned i=0;i<sizeof(idr);++i)enc[i]=(uint8_t)(idr[i]^0x33);
    make_header(hdr,sizeof(enc),K_SCREEN_VIDEO_FRAME);
    send_all(fd,hdr,128);send_all(fd,enc,sizeof(enc));        /* whole body is AES-CTR, no tag */
    wait_aus(1);
    assert(aes_update_calls==1);
    close(fd);wait_thread_end();stop_alt_receiver();
    assert(aes_final_calls==1 && !g_alt_aes_valid);
}

static void test_cable_regression(void)
{
    reset_mocks();
    g_aes_ctr_init=mock_aes_init;g_aes_ctr_update=mock_aes_update;g_aes_ctr_final=mock_aes_final;g_derive_screen=mock_derive;
    /* (a) captured master key, no hook exports at all: legacy path, byte-for-byte AES-CTR over the whole body. */
    set_hook_exports(0);g_master_valid=1;
    run_aes_stream(50);
    assert(mock_open_calls==0 && mock_frame_calls==0 && mock_close_calls==0);
    /* (b) master key present AND hook exports present (wireless hook loaded, cable session): exports must stay untouched. */
    reset_mocks();set_hook_exports(1);g_master_valid=1;
    run_aes_stream(51);
    assert(mock_open_calls==0 && mock_frame_calls==0 && mock_close_calls==0);
    /* (c) no master key, no exports: unchanged failure ("no captured session AES key"). */
    reset_mocks();set_hook_exports(0);g_master_valid=0;
    assert(begin_receiver((void *)1,52)==-1 && g_alt_listen<0 && !g_alt_paired && aes_init_calls==0);
    /* (d) no master key, wired hook (abi -1) or alt disabled in the hook (abi 0): also unchanged failure, exports unused. */
    reset_mocks();set_hook_exports(1);g_master_valid=0;mock_abi_value=-1;
    assert(begin_receiver((void *)1,53)==-1 && mock_open_calls==0);
    mock_abi_value=0;
    assert(begin_receiver((void *)1,54)==-1 && mock_open_calls==0);
    /* (e) partial export set never counts as present. */
    reset_mocks();set_hook_exports(1);g_wl_close=NULL;g_master_valid=0;
    assert(begin_receiver((void *)1,55)==-1 && mock_open_calls==0);
    stop_alt_receiver();
    puts("cable regression: AES-CTR path unchanged, exports untouched, failures unchanged PASS");
}

static void test_advert_gate(void)
{
    reset_mocks();
    unsetenv("CARPLAY_DIO_OWNER_MODE");
    set_hook_exports(0);
    assert(gen2_wl_advert_allowed());                         /* cable, no hook exports: unchanged */
    set_hook_exports(1);mock_abi_value=-1;
    assert(gen2_wl_advert_allowed());                         /* wired hook */
    mock_abi_value=0;
    assert(!gen2_wl_advert_allowed());                        /* wireless hook, alt not enabled */
    mock_abi_value=1;
    assert(gen2_wl_advert_allowed());                         /* wireless + CP_WIRELESS_ALT=1 + marker */
    g_wl_close=NULL;
    assert(!gen2_wl_advert_allowed());                        /* abi 1 but exports incomplete */
    set_hook_exports(0);
    setenv("CARPLAY_DIO_OWNER_MODE","wireless",1);
    assert(!gen2_wl_advert_allowed());                        /* wireless owner, old hook without exports: withheld */
    setenv("CARPLAY_DIO_OWNER_MODE","wired",1);
    assert(gen2_wl_advert_allowed());
    unsetenv("CARPLAY_DIO_OWNER_MODE");
    assert(mibr_alt111_wireless_ready()==g_enabled);
    puts("L4 advert gate: truth table PASS");
}

int main(void)
{
    char root[]="/tmp/alt111-wl-paired-XXXXXX",status[192],log[192];
    assert(mkdtemp(root));
    p_CFRetain=test_retain;p_CFRelease=test_release;
    snprintf(status,sizeof(status),"%s/status",root);g2_status_path=status;
    snprintf(log,sizeof(log),"%s/log",root);g_log_path=log;
    snprintf(recovery_path,sizeof(recovery_path),"%s/recovery",root);
    signal(SIGPIPE,SIG_IGN);
    assert(alt111_control_init(&g2_control,1)==ALT111_OK);
    g_enabled=1;
    alt111_profile_mu1440(&g2_profile,0);
    alt111_policy_defaults(&g2_policy.config);
    test_paired_stream();
    test_auth_failure_is_terminal();
    test_cable_regression();
    test_advert_gate();
    {   /* Diagnostics must have been written, and must not contain key material (the mock key is never passed to the library). */
        char cmd[800];
        snprintf(cmd,sizeof(cmd),"grep -q 'WL111 packet #1 op=1' %s && grep -q 'WL111 summary packets=' %s && grep -q 'WL111 decrypt FAILED' %s",log,log,log);
        assert(system(cmd)==0);
    }
    puts("WIRELESS_PAIRED_SOURCE_TEST=PASS");
    return 0;
}
