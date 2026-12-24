// fault — the thread and frames of a native abort, for the launcher's crash report.
//
// The game dies of aborts in Godot or Mono code (a FORTIFY "destroyed mutex",
// a Godot FATAL) on threads logcat names only by number, and Mono's handler
// exits before Android writes a tombstone. This records them itself:
//
//   SIGABRT              record this thread's frames, then the old handler
//   SIGSEGV/SIGBUS/SIGILL note the fault's registers, then the old handler.
//                        Mono turns most of these into a NullReferenceException
//                        and returns: the note is dropped, nothing written. A
//                        real crash ends in abort() or exit(), which record it.
//   exit()               the noted fault, if this thread has one, then the
//                        thread that started exit. If Mono is exiting from a
//                        fault handler, skip the remaining static destructors:
//                        Godot still has live threads using its strings and locks.
//
// Records go to <dir>/native-fault.log, emptied each launch. Each frame is a
// library and an offset into it, readable against the stripped engine:
//
//   === native fault ===
//   event: SIGABRT
//   tid: 7756
//   thread: WorkerThread
//   pc  0x000000000008c3a4 libc.so
//   #02 0x00000000025f1e10 libgodot_android.so
//
// Only async-signal-safe calls on this path: syscalls into static buffers, no
// malloc or stdio. Memory is read through a pipe (write() fails with EFAULT on
// a bad address), so a broken frame pointer ends the walk instead of faulting.

// pipe2
#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#define TAG "STS2DualScreen"
#include "ds_log.h"
#define EXPORT __attribute__((visibility("default")))

#define FAULT_FILE "/native-fault.log"
#define MAX_FRAMES 48
#define MAX_RECORDS 4
// Notes of faults whose handler has not returned yet, one per thread.
#define MAX_NOTES 8
// A frame record further than this from the last one is not on the same stack.
#define MAX_FRAME_BYTES (1u << 20)
// 48-bit user addresses: masks off pointer authentication and tag bits.
#define ADDRESS_MASK 0x0000ffffffffffffull
#define PATH_LEN 96
#define MAPS_LINE 512
// prctl(PR_GET_NAME) fills 16 bytes.
#define THREAD_NAME_LEN 16
// A note older than this was left by a handler that never returned. Mono's
// crash path (print, then exit) runs well inside it.
#define NOTE_MAX_AGE_NS 30000000000LL
// How long a thread waits for another's record before writing its own.
#define BUSY_WAIT_STEPS 200
#define BUSY_WAIT_NS 1000000L

static const int k_signals[] = {SIGABRT, SIGSEGV, SIGBUS, SIGILL};
#define SIGNAL_COUNT (int)(sizeof k_signals / sizeof k_signals[0])

typedef struct {
    atomic_int tid; // 0 when free
    int sig;
    long long when_ns;
    uintptr_t pc, lr, fp;
} fault_note;

static int g_fd = -1;
static int g_probe[2] = {-1, -1};
static int g_installed;
static struct sigaction g_prev[SIGNAL_COUNT];
static fault_note g_notes[MAX_NOTES];
static atomic_int g_busy;
static atomic_int g_records;
// The thread whose abort is recorded: abort() raised again by an old handler is not.
static atomic_int g_abort_tid;

// Under g_busy.
static char g_out[1024];
static size_t g_out_len;
static uintptr_t g_frames[MAX_FRAMES];
static uintptr_t g_rel[MAX_FRAMES];
static char g_paths[MAX_FRAMES][PATH_LEN];
static char g_maps[4096];
static char g_line[MAPS_LINE];

// ── output ─────────────────────────────────────────────────────────────────

static void out_flush(void) {
    size_t done = 0;
    while (done < g_out_len) {
        ssize_t n = write(g_fd, g_out + done, g_out_len - done);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            break;
        }
        done += (size_t)n;
    }
    g_out_len = 0;
}

static void out_str(const char *s) {
    while (*s) {
        if (g_out_len == sizeof g_out) {
            out_flush();
        }
        g_out[g_out_len++] = *s++;
    }
}

static void out_hex(uintptr_t v) {
    char s[19] = "0x";
    for (int i = 0; i < 16; i++) {
        s[2 + i] = "0123456789abcdef"[(v >> (60 - 4 * i)) & 0xf];
    }
    s[18] = 0;
    out_str(s);
}

static void out_dec(long v) {
    char s[24];
    int i = (int)sizeof s - 1;
    int negative = v < 0;
    unsigned long u = negative ? (unsigned long)-v : (unsigned long)v;
    s[i] = 0;
    do {
        s[--i] = (char)('0' + u % 10);
        u /= 10;
    } while (u && i > 1);
    if (negative) {
        s[--i] = '-';
    }
    out_str(s + i);
}

// ── stack walk ─────────────────────────────────────────────────────────────

// Copies n bytes from addr; 0 if they are not readable.
static int read_mem(uintptr_t addr, void *dst, size_t n) {
    if (write(g_probe[1], (const void *)addr, n) != (ssize_t)n) {
        return 0;
    }
    return read(g_probe[0], dst, n) == (ssize_t)n;
}

// pc, lr, then the AArch64 frame records: [fp] = caller's fp, [fp+8] = return address.
static int walk(uintptr_t pc, uintptr_t lr, uintptr_t fp) {
    int n = 0;
    g_frames[n++] = pc & ADDRESS_MASK;
    if (lr) {
        g_frames[n++] = lr & ADDRESS_MASK;
    }
    while (n < MAX_FRAMES && fp && (fp & 0xf) == 0) {
        uintptr_t record[2];
        if (!read_mem(fp, record, sizeof record)) {
            break;
        }
        uintptr_t next = record[0];
        uintptr_t ret = record[1] & ADDRESS_MASK;
        if (!ret) {
            break;
        }
        g_frames[n++] = ret;

        // Stacks grow down: each caller's frame sits above its callee's.
        if (next <= fp || next - fp > MAX_FRAME_BYTES) {
            break;
        }
        fp = next;
    }
    return n;
}

// ── /proc/self/maps ────────────────────────────────────────────────────────

static uintptr_t parse_hex(const char **p) {
    uintptr_t v = 0;
    for (;;) {
        char c = **p;
        int d = (c >= '0' && c <= '9') ? c - '0' : (c >= 'a' && c <= 'f') ? c - 'a' + 10 : -1;
        if (d < 0) {
            return v;
        }
        v = (v << 4) | (uintptr_t)d;
        (*p)++;
    }
}

static void skip_field(const char **p) {
    while (**p == ' ') {
        (*p)++;
    }
    while (**p && **p != ' ') {
        (*p)++;
    }
}

// "start-end perms offset dev inode path": names the frames inside an executable mapping.
static void match_line(const char *line, int n) {
    const char *p = line;
    uintptr_t start = parse_hex(&p);
    if (*p++ != '-') {
        return;
    }
    uintptr_t end = parse_hex(&p);
    if (*p++ != ' ' || strlen(p) < 5 || p[2] != 'x') {
        return;
    }
    p += 5;
    uintptr_t offset = parse_hex(&p);
    skip_field(&p); // dev
    skip_field(&p); // inode
    while (*p == ' ') {
        p++;
    }
    const char *slash = strrchr(p, '/');
    const char *name = slash ? slash + 1 : (*p ? p : "[anon]");

    for (int i = 0; i < n; i++) {
        if (g_paths[i][0] || g_frames[i] < start || g_frames[i] >= end) {
            continue;
        }
        strncpy(g_paths[i], name, PATH_LEN - 1);
        g_paths[i][PATH_LEN - 1] = 0;
        g_rel[i] = g_frames[i] - start + offset;
    }
}

static void resolve(int n) {
    for (int i = 0; i < n; i++) {
        g_paths[i][0] = 0;
    }
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return;
    }
    size_t len = 0;
    ssize_t r;
    while ((r = read(fd, g_maps, sizeof g_maps)) > 0) {
        for (ssize_t k = 0; k < r; k++) {
            if (g_maps[k] != '\n') {
                if (len < sizeof g_line - 1) {
                    g_line[len++] = g_maps[k];
                }
                continue;
            }
            g_line[len] = 0;
            match_line(g_line, n);
            len = 0;
        }
    }
    close(fd);
}

// ── records ────────────────────────────────────────────────────────────────

static const char *signal_name(int sig) {
    switch (sig) {
    case SIGABRT: return "SIGABRT";
    case SIGSEGV: return "SIGSEGV";
    case SIGBUS: return "SIGBUS";
    case SIGILL: return "SIGILL";
    default: return "signal";
    }
}

// One record at a time; a second thread waits a little, then gives up.
static int lock_records(void) {
    for (int i = 0; i < BUSY_WAIT_STEPS; i++) {
        int expected = 0;
        if (atomic_compare_exchange_strong(&g_busy, &expected, 1)) {
            return 1;
        }
        struct timespec ts = {0, BUSY_WAIT_NS};
        nanosleep(&ts, NULL);
    }
    return 0;
}

static void record(const char *event, uintptr_t pc, uintptr_t lr, uintptr_t fp) {
    if (g_fd < 0 || atomic_fetch_add(&g_records, 1) >= MAX_RECORDS) {
        return;
    }
    if (!lock_records()) {
        return;
    }
    int n = walk(pc, lr, fp);
    resolve(n);

    char name[THREAD_NAME_LEN + 1] = {0};
    prctl(PR_GET_NAME, name);

    out_str("=== native fault ===\nevent: ");
    out_str(event);
    out_str("\ntid: ");
    out_dec(gettid());
    out_str("\nthread: ");
    out_str(name);
    out_str("\n");
    for (int i = 0; i < n; i++) {
        if (i == 0) {
            out_str("pc  ");
        } else if (i == 1 && lr) {
            out_str("lr  ");
        } else {
            out_str("#");
            if (i < 10) {
                out_str("0");
            }
            out_dec(i);
            out_str(" ");
        }
        if (g_paths[i][0]) {
            out_hex(g_rel[i]);
            out_str(" ");
            out_str(g_paths[i]);
        } else {
            out_hex(g_frames[i]);
            out_str(" ?");
        }
        out_str("\n");
    }
    out_flush();
    atomic_store(&g_busy, 0);
}

static long long now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static fault_note *note_of(int tid) {
    for (int i = 0; i < MAX_NOTES; i++) {
        if (atomic_load(&g_notes[i].tid) == tid) {
            return &g_notes[i];
        }
    }
    return NULL;
}

// This thread's slot (left over or free), or NULL when all are taken.
static fault_note *claim_note(int tid) {
    fault_note *note = note_of(tid);
    for (int i = 0; i < MAX_NOTES && !note; i++) {
        int expected = 0;
        if (atomic_compare_exchange_strong(&g_notes[i].tid, &expected, tid)) {
            note = &g_notes[i];
        }
    }
    return note;
}

// The fault this thread is still handling, if recent; recorded in its place.
static int record_note(void) {
    fault_note *note = note_of(gettid());
    if (!note) {
        return 0;
    }
    int fresh = now_ns() - note->when_ns < NOTE_MAX_AGE_NS;
    if (fresh) {
        record(signal_name(note->sig), note->pc, note->lr, note->fp);
    }
    atomic_store(&note->tid, 0);
    return fresh;
}

// ── handlers ───────────────────────────────────────────────────────────────

static void chain(int slot, int sig, siginfo_t *info, void *uc) {
    struct sigaction *prev = &g_prev[slot];
    if (prev->sa_flags & SA_SIGINFO) {
        prev->sa_sigaction(sig, info, uc);
        return;
    }
    if (prev->sa_handler == SIG_IGN) {
        return;
    }
    if (prev->sa_handler == SIG_DFL) {
        // Back to the default; abort() or the faulting instruction raises it again.
        struct sigaction dfl;
        memset(&dfl, 0, sizeof dfl);
        dfl.sa_handler = SIG_DFL;
        sigaction(sig, &dfl, NULL);
        return;
    }
    prev->sa_handler(sig);
}

static void on_signal(int sig, siginfo_t *info, void *uc) {
    int saved = errno;
    int slot = 0;
    while (slot < SIGNAL_COUNT - 1 && k_signals[slot] != sig) {
        slot++;
    }
    const mcontext_t *m = &((const ucontext_t *)uc)->uc_mcontext;

    // An abort: the noted fault that led to it, or this thread's own frames.
    if (sig == SIGABRT) {
        int expected = 0;
        int first = atomic_compare_exchange_strong(&g_abort_tid, &expected, gettid());
        if (first && !record_note()) {
            record("SIGABRT", m->pc, m->regs[30], m->regs[29]);
        }
        errno = saved;
        chain(slot, sig, info, uc);
        return;
    }

    // A fault: noted, and dropped if the old handler returns (a managed exception).
    fault_note *note = claim_note(gettid());
    if (note) {
        note->sig = sig;
        note->when_ns = now_ns();
        note->pc = m->pc;
        note->lr = m->regs[30];
        note->fp = m->regs[29];
    }
    errno = saved;
    chain(slot, sig, info, uc);
    if (note) {
        atomic_store(&note->tid, 0);
    }
}

static void on_exit_record(void) {
    int fatal_fault = record_note();
    record("exit()", (uintptr_t)__builtin_return_address(0), 0, (uintptr_t)__builtin_frame_address(0));
    if (fatal_fault) {
        // Both records use write(). Keep a nonzero status for GameCrashReport.
        _exit(EXIT_FAILURE);
    }
}

EXPORT int ds_fault_install(const char *dir) {
    if (g_installed) {
        return 1;
    }
    char path[512];
    size_t len = strlen(dir);
    if (len + sizeof FAULT_FILE > sizeof path) {
        LOGW("fault recorder: path too long");
        return 0;
    }
    memcpy(path, dir, len);
    memcpy(path + len, FAULT_FILE, sizeof FAULT_FILE);

    g_fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_APPEND | O_CLOEXEC, 0600);
    if (g_fd < 0) {
        LOGW("fault recorder: cannot open %s: %s", path, strerror(errno));
        return 0;
    }
    if (pipe2(g_probe, O_CLOEXEC | O_NONBLOCK) != 0) {
        LOGW("fault recorder: no pipe: %s", strerror(errno));
        close(g_fd);
        g_fd = -1;
        return 0;
    }

    // Over Mono's handlers, installed before any managed code ran; each chains on.
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = on_signal;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (int i = 0; i < SIGNAL_COUNT; i++) {
        sigaction(k_signals[i], &sa, &g_prev[i]);
    }
    atexit(on_exit_record);
    g_installed = 1;
    return 1;
}
