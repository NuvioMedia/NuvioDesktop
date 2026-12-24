#include <mpv/client.h>
#include <stdio.h>
#include <string.h>
#include <stdbool.h>
int main(int argc, char **argv) {
    if (argc != 2) return 2;
    mpv_handle *h=mpv_create();
    if (!h) return 3;
    const char *opts[][2]={{"config","no"},{"load-scripts","no"},{"vo","null"},{"ao","null"},{"hwdec","no"},{"untimed","yes"}};
    for (unsigned i=0;i<sizeof(opts)/sizeof(opts[0]);i++) if(mpv_set_option_string(h,opts[i][0],opts[i][1])<0)return 4;
    if(mpv_initialize(h)<0)return 5;
    const char *cmd[]={"loadfile",argv[1],NULL};
    if(mpv_command(h,cmd)<0)return 6;
    bool loaded=false, ended=false;
    for(int i=0;i<200;i++) {
        mpv_event *e=mpv_wait_event(h,0.25);
        if(e->event_id==MPV_EVENT_FILE_LOADED) {
            loaded=true;
            char *codec=mpv_get_property_string(h,"video-codec");
            printf("ARM64 video codec: %s\n",codec ? codec : "(unknown)");
            mpv_free(codec);
        }
        if(e->event_id==MPV_EVENT_END_FILE) {
            mpv_event_end_file *end=e->data;
            ended=end && end->reason==MPV_END_FILE_REASON_EOF && end->error>=0;
            break;
        }
    }
    mpv_terminate_destroy(h);
    if(!loaded || !ended) {fprintf(stderr,"Playback failed: loaded=%d ended=%d\n",loaded,ended);return 7;}
    puts("ARM64 MPV decode test passed.");
    return 0;
}
