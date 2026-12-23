#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <sound/asound.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "SBridgeGain", __VA_ARGS__)
static volatile sig_atomic_t stopping;
static void stop(int sig) { stopping = 1; }

static int gain(int fd, unsigned id) {
    struct snd_ctl_elem_value v = {.id.numid = id};
    return ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, &v) < 0 ? -1 : (int)v.value.enumerated.item[0];
}

static int set_gain(int fd, unsigned id, unsigned value) {
    struct snd_ctl_elem_value v = {.id.numid = id};
    v.value.enumerated.item[0] = value;
    return ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &v) >= 0 && gain(fd, id) == (int)value;
}

int main(void) {
    struct stat input;
    if (getuid() != 0 || fstat(STDIN_FILENO, &input) || !S_ISFIFO(input.st_mode)) return 1;
    int fd = open("/dev/snd/controlC0", O_RDWR | O_CLOEXEC);
    if (fd < 0 || flock(fd, LOCK_EX | LOCK_NB)) {
        LOG("Mixer unavailable errno=%d", errno);
        return 2;
    }
    const char *names[] = {"Audio_PGA1_Setting", "Audio_PGA2_Setting"};
    int saved[2], touched[2] = {0};
    for (unsigned n = 0; n < 2; ++n) {
        struct snd_ctl_elem_info info = {.id.numid = 23 + n};
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) ||
            strcmp((char *)info.id.name, names[n]) ||
            info.type != SNDRV_CTL_ELEM_TYPE_ENUMERATED || info.count != 1 ||
            info.value.enumerated.items != 6 || strcmp(info.value.enumerated.name, "0Db")) return 3;
        saved[n] = gain(fd, 23 + n);
        if (saved[n] < 0 || saved[n] > 5) return 4;
    }

    struct sigaction action = {.sa_handler = stop};
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGINT, &action, NULL);
    sigaction(SIGHUP, &action, NULL);
    int ok = 1;
    for (unsigned n = 0; n < 2 && ok && !stopping; ++n) {
        if (!saved[n]) continue;
        touched[n] = 1;
        ok = set_gain(fd, 23 + n, 0);
    }
    LOG("Saved indices %d,%d active %d,%d", saved[0], saved[1], gain(fd, 23), gain(fd, 24));
    // The root audio server owns the write end. Roll back partial changes on failure.
    char b;
    while (ok && !stopping) {
        ssize_t len = read(STDIN_FILENO, &b, 1);
        if (len == 0 || (len < 0 && errno != EINTR)) break;
    }
    for (unsigned n = 0; n < 2; ++n) {
        if (!touched[n]) continue;
        for (int attempt = 0; attempt < 5; ++attempt) {
            // Preserve a nonzero gain selected independently by the audio driver.
            int current = gain(fd, 23 + n);
            if (current > 0 || (current == 0 && set_gain(fd, 23 + n, saved[n]))) break;
            usleep(20000);
        }
    }
    LOG("Released indices %d,%d", gain(fd, 23), gain(fd, 24));
    close(fd);
    return ok ? 0 : 5;
}
