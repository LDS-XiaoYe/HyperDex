#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifndef STATE
#define STATE "/data/adb/odex_index"
#define SYSTEM "/data/system"
#define CONFIG "/data/adb/lspd/config"
#define APP "/system/bin/app_process"
#define LOGCAT "/system/bin/logcat"
#endif

static char *module;
static char since[32];
static pid_t logger;
static volatile sig_atomic_t stopping;
static void stop(int sig) { (void)sig; stopping=1; }

static int worker(const char *failure, const char *mode) {
    pid_t child=fork();
    if (child<0) { perror("fork"); return 0; }
    if (!child) {
        if (failure)
            execl(APP, APP, "/system/bin", "HyperDex", "failure", module, since, failure, (char *)NULL);
        else
            execl(APP, APP, "/system/bin", "HyperDex", "scan", module, mode, (char *)NULL);
        perror(APP);
        _exit(127);
    }
    int status;
    while (waitpid(child,&status,0)<0) {
        if (errno!=EINTR) { perror("waitpid"); return 0; }
    }
    if (status) fprintf(stderr,"HyperDex worker status %d\n",status);
    return status==0;
}

static int listen_crashes(void) {
    int p[2];
    if (pipe2(p,O_CLOEXEC)<0) return -1;
    snprintf(since,sizeof since,"%lld",(long long)time(NULL));
    pid_t parent=getpid();
    logger=fork();
    if (!logger) {
        prctl(PR_SET_PDEATHSIG,SIGKILL);
        if (getppid()!=parent || dup2(p[1],STDOUT_FILENO)<0) _exit(1);
        unsetenv("CLASSPATH");
        execl(LOGCAT,LOGCAT,"-b","crash","--uid=1082","-v","epoch","-T","1",
              "-e","Failed to execute.*dex2oat64.*Permission denied","-s","DEBUG:F",(char *)NULL);
        perror(LOGCAT);
        _exit(127);
    }
    close(p[1]);
    if (logger<0) { close(p[0]); return -1; }
    return p[0];
}

static const unsigned changes=IN_CLOSE_WRITE|IN_MOVED_TO|IN_CREATE|IN_MOVE_SELF|IN_DELETE_SELF;

// Build a fresh set before releasing the old one. Check for changes during the scan,
// including a new oat/arm64 directory that did not exist at the previous scan.
static int watches(int old, int *pending) {
    FILE *in=fopen(STATE "/watches","r");
    if (!in) return old;
    int fd=inotify_init1(IN_CLOEXEC|IN_NONBLOCK);
    if (fd<0) { perror("inotify"); fclose(in); return old; }
    char line[PATH_MAX+32], path[PATH_MAX+32];
    while (fgets(line,sizeof line,in)) {
        char *dir;
        long long stamp=strtoll(line,&dir,10);
        if (*dir++!=' ') continue;
        dir[strcspn(dir,"\n")]=0;
        size_t n=strlen(dir);
        if (!n || n>=PATH_MAX) continue;
        strcpy(path,dir);
        if (inotify_add_watch(fd,path,changes)<0) { perror(path); continue; }
        strcpy(path+n,"/oat");
        inotify_add_watch(fd,path,changes);
        strcpy(path+n,"/oat/arm64");
        inotify_add_watch(fd,path,changes);
        struct stat st;
        strcpy(path+n,"/oat/arm64/base.vdex");
        int ready=!stat(path,&st) && S_ISREG(st.st_mode);
        strcpy(path+n,"/oat/arm64/base.odex");
        long long current=0;
        if (ready && !stat(path,&st) && st.st_size>0)
            current=(long long)st.st_mtim.tv_sec*1000+st.st_mtim.tv_nsec/1000000;
        if (pending && current!=stamp) *pending=1;
    }
    fclose(in);
    if (old>=0) close(old);
    return fd;
}

enum { FULL_SCAN=1, SCOPE_CHANGE=2 };

static int events(int fd,int control,int config,int *recover) {
    _Alignas(struct inotify_event) char buf[8192];
    ssize_t count=read(fd,buf,sizeof buf);
    int scan=0;
    for (ssize_t i=0;i<count;) {
        struct inotify_event *e=(void *)(buf+i);
        i+=sizeof *e+e->len;
        if (!e->len) { scan=1; continue; }
        const char *name=e->name;
        if (e->wd==config) {
            if (!strcmp(name,"modules_config.db") || !strcmp(name,"modules_config.db-wal"))
                scan|=SCOPE_CHANGE;
            continue;
        } else if (e->wd==control) {
            if (strcmp(name,"request")) continue;
            char cmd[16];
            FILE *f=fopen(STATE "/request","r");
            if (f) {
                if (fgets(cmd,sizeof cmd,f) && !strcmp(cmd,"stop\n")) stopping=1;
                fclose(f);
            }
            *recover=1;
        } else if (strcmp(name,"packages.list") && strcmp(name,"oat") && strcmp(name,"arm64")
                   && strcmp(name,"base.odex") && strcmp(name,"base.vdex")) continue;
        scan|=FULL_SCAN;
    }
    return scan;
}

static long long millis(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC,&t);
    return (long long)t.tv_sec*1000+t.tv_nsec/1000000;
}

int main(int argc,char **argv) {
    if (argc!=2) return 1;
    module=argv[1];
    int lock=open(STATE "/lock",O_RDWR|O_CREAT|O_CLOEXEC,0600);
    struct flock exclusive={.l_type=F_WRLCK,.l_whence=SEEK_SET};
    if (lock<0 || fcntl(lock,F_SETLK,&exclusive)<0) {
        if (errno==EAGAIN || errno==EACCES) return 0;
        perror("lock"); return 1;
    }
    signal(SIGTERM,stop);
    signal(SIGINT,stop);
    int base=inotify_init1(IN_CLOEXEC|IN_NONBLOCK);
    int control=inotify_add_watch(base,STATE,IN_CLOSE_WRITE|IN_MOVED_TO);
    if (control<0) { perror(STATE); return 1; }
    if (inotify_add_watch(base,SYSTEM,changes)<0) perror(SYSTEM);
    // Watch actual writes, not SQLite read connections closing or dex2oat index updates.
    int config=inotify_add_watch(base,CONFIG,IN_MODIFY|IN_MOVED_TO|IN_MOVED_FROM|IN_DELETE);
    if (config<0) perror(CONFIG);
    struct pollfd p[]={{base,POLLIN,0},{-1,POLLIN,0},{listen_crashes(),POLLIN,0}};
    char line[8192],buf[4096];
    size_t used=0;
    int pending=1,recover=1,recheck=0;
    long long deadline=0;
    fprintf(stderr,"watch started\n");
    while (!stopping) {
        // Unrelated writes in /data/system must not postpone a queued scan.
        long long delay=deadline-millis();
        int timeout=recover?0:!pending?-1:delay>0?(int)delay:0;
        int result=poll(p,3,timeout);
        if (result<0) {
            if (errno==EINTR) continue;
            perror("poll"); break;
        }
        int changeset=p[0].revents ? events(base,control,config,&recover) : 0;
        if (stopping) break;
        if (p[1].revents) changeset|=events(p[1].fd,-1,-1,&recover);
        if (changeset) {
            if (!pending || (changeset & FULL_SCAN)) deadline=millis()+250;
            pending|=changeset;
            recheck=0;
        }
        if (p[2].revents) {
            ssize_t n=read(p[2].fd,buf,sizeof buf);
            if (!n || (n<0 && errno!=EINTR)) {
                close(p[2].fd);
                p[2].fd=-1;
                fprintf(stderr,"crash listener stopped\n");
            }
            for (ssize_t i=0;i<n;i++) {
                if (buf[i]!='\n') {
                    if (used<sizeof line) line[used++]=buf[i];
                    continue;
                }
                if (used<sizeof line) {
                    line[used]=0;
                    // Only prefilter literals required by ArtFailure.FAILURE.
                    // Java still verifies the full record, timestamp and current scope.
                    if (strstr(line,"Failed to execute (/proc/self/fd/") &&
                        strstr(line,"--compiler-filter=speed-profile ") &&
                        strstr(line,"/oat/arm64/base.odex ") && strstr(line,"Permission denied")) {
                        if (worker(line,NULL)) p[1].fd=watches(p[1].fd,&pending);
                    }
                }
                used=0;
            }
        }
        if (recover || (pending && millis()>=deadline)) {
            int ok=worker(NULL,recover?"recover":pending==SCOPE_CHANGE?"scope":"");
            pending=recover=0;
            // Bound retries if the two runtimes report different timestamp precision.
            if (ok) p[1].fd=watches(p[1].fd,recheck?NULL:&pending);
            recheck=pending;
            if (pending) deadline=millis()+250;
        }
    }
    if (logger>0) { kill(logger,SIGKILL); waitpid(logger,NULL,0); }
    fprintf(stderr,"watch stopped\n");
    return 0;
}
