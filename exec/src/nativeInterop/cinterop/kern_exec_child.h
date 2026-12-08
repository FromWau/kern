// The child half of a start, shared by kern_exec_spawn in spawn.def and by the JVM's spawn helper, so both run
// one copy of what happens between the start and the exec.
#ifndef KERN_EXEC_CHILD_H
#define KERN_EXEC_CHILD_H

// glibc declares pipe2 and environ only with _GNU_SOURCE.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

// The headers Kotlin/Native builds against predate pidfds and close_range; these values are the same on every Linux
// architecture.
#ifndef SYS_pidfd_open
#define SYS_pidfd_open 434
#endif
#ifndef P_PIDFD
#define P_PIDFD 3
#endif
#ifndef SYS_close_range
#define SYS_close_range 436
#endif
#ifndef CLOSE_RANGE_CLOEXEC
#define CLOSE_RANGE_CLOEXEC (1U << 2)
#endif

// The step of a start that failed; kern_exec_spawn returns it negated. SpawnHelperProtocol.kt holds the JVM copy.
#define KERN_EXEC_STEP_START 1
#define KERN_EXEC_STEP_CHDIR 2
#define KERN_EXEC_STEP_EXEC 3

// The kernel's dirent of getdents64, which glibc declares only from 2.30 on.
struct kern_exec_dirent {
    uint64_t ino;
    int64_t off;
    unsigned short reclen;
    unsigned char type;
    char name[];
};

// The open-file limit, 1024 where the system cannot say; taken before a fork, as sysconf is not async-signal-safe.
static long kern_exec_fd_limit(void) {
    long limit = sysconf(_SC_OPEN_MAX);
    return limit > 0 ? limit : 1024;
}

// Marks every descriptor from first on close-on-exec, for kernels without CLOSE_RANGE_CLOEXEC. Async-signal-safe:
// it lists /proc/self/fd with raw getdents64, since counting up to the open-file limit takes minutes where a container
// sets it near 2^30, and counts only where /proc is not mounted.
static void kern_exec_cloexec_from(int first, long fd_limit) {
    int folder = open("/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (folder < 0) {
        for (long fd = first; fd < fd_limit; fd++) fcntl((int) fd, F_SETFD, FD_CLOEXEC);
        return;
    }
    char buffer[4096] __attribute__((aligned(8)));
    for (;;) {
        long size = syscall(SYS_getdents64, folder, buffer, sizeof buffer);
        if (size <= 0) break;
        for (long at = 0; at < size;) {
            struct kern_exec_dirent *entry = (struct kern_exec_dirent *) (buffer + at);
            at += entry->reclen;
            int fd = 0;
            const char *digit = entry->name;
            if (*digit == 0) continue;
            for (; *digit >= '0' && *digit <= '9'; digit++) fd = fd * 10 + (*digit - '0');
            if (*digit == 0 && fd >= first) fcntl(fd, F_SETFD, FD_CLOEXEC);
        }
    }
    close(folder);
}

// Sets signal to its default, ignoring it first: a pending one is then dropped instead of acted on by the default.
static int kern_exec_drop_then_default(int signal) {
    struct sigaction action;
    action.sa_handler = SIG_IGN;
    action.sa_flags = 0;
    sigemptyset(&action.sa_mask);
    if (sigaction(signal, &action, 0) != 0) return -1;
    action.sa_handler = SIG_DFL;
    return sigaction(signal, &action, 0);
}

// Sends this child's own pidfd to the parent, which then names this process however soon its pid is reused, as a pidfd
// the parent opened by pid after the fork would not; sends none where pidfds are missing. Async-signal-safe.
static void kern_exec_send_own_pidfd(int socket) {
    // The raw call: glibc's getpid may answer a value cached before the fork.
    int pidfd = (int) syscall(SYS_pidfd_open, (pid_t) syscall(SYS_getpid), 0);
    char byte = 0;
    struct iovec data = { &byte, 1 };
    char control[CMSG_SPACE(sizeof(int))];
    struct msghdr message = { 0 };
    message.msg_iov = &data;
    message.msg_iovlen = 1;
    if (pidfd >= 0) {
        message.msg_control = control;
        message.msg_controllen = sizeof control;
        struct cmsghdr *header = CMSG_FIRSTHDR(&message);
        header->cmsg_level = SOL_SOCKET;
        header->cmsg_type = SCM_RIGHTS;
        header->cmsg_len = CMSG_LEN(sizeof(int));
        *(int *) CMSG_DATA(header) = pidfd;
    }
    while (sendmsg(socket, &message, 0) < 0 && errno == EINTR) {}
}

// Runs between fork and exec, so only async-signal-safe calls. Reports the failing step and errno on report_fd. The
// program starts with mask blocked, as exec keeps the mask of the thread that calls it.
static void kern_exec_child(const char *path, char *const argv[], char *const envp[], const char *cwd,
                            int stdin_fd, int stdout_fd, int stderr_fd, int report_fd, int pidfd_socket,
                            long fd_limit, int new_session, const sigset_t *mask) {
    int step = KERN_EXEC_STEP_START;
    kern_exec_send_own_pidfd(pidfd_socket);
    // Copies above 2 first: a dup2 onto its own source does nothing and would leave that fd close-on-exec.
    int report = fcntl(report_fd, F_DUPFD_CLOEXEC, 3);
    if (report < 0) {
        // report_fd is close-on-exec too, only maybe below 3; nothing is moved onto it before this exit.
        int message[2] = { step, errno };
        while (write(report_fd, message, sizeof message) < 0 && errno == EINTR) {}
        _exit(127);
    }
    int sources[3] = {
        fcntl(stdin_fd, F_DUPFD_CLOEXEC, 3),
        fcntl(stdout_fd, F_DUPFD_CLOEXEC, 3),
        fcntl(stderr_fd, F_DUPFD_CLOEXEC, 3),
    };
    for (int i = 0; i < 3; i++) {
        if (sources[i] < 0) goto failed;
    }
    // A new session's leader leads its process group too, and may not call setpgid.
    if (new_session ? setsid() < 0 : setpgid(0, 0) != 0) goto failed;
    if (cwd != 0) {
        step = KERN_EXEC_STEP_CHDIR;
        if (chdir(cwd) != 0) goto failed;
        step = KERN_EXEC_STEP_START;
    }
    for (int i = 0; i < 3; i++) {
        while (dup2(sources[i], i) < 0) {
            if (errno != EINTR) goto failed;
        }
    }
    // Every descriptor opened without close-on-exec would reach the program; CLOSE_RANGE_CLOEXEC needs Linux 5.11.
    if (syscall(SYS_close_range, 3, ~0U, CLOSE_RANGE_CLOEXEC) != 0) kern_exec_cloexec_from(3, fd_limit);
    // After a fork, signals stay blocked until mask is put back, since a handler of this process would run its code
    // here; the JVM's helper runs with no handler, its exec having reset them. A handled one that arrived meanwhile is
    // dropped, since the parent handled it and the child has left its group. Only one sent to the child's pid between
    // the ignore and the default of kern_exec_drop_then_default still acts. An ignore stays.
    for (int signal = 1; signal < NSIG; signal++) {
        struct sigaction current;
        if (sigaction(signal, 0, &current) != 0) continue;
        // The default and the ignore are the same values with or without SA_SIGINFO.
        if (current.sa_handler == SIG_DFL || current.sa_handler == SIG_IGN) continue;
        if (kern_exec_drop_then_default(signal) != 0) goto failed;
    }
    // These even when ignored: an inherited ignore would hide a failed write and have the system reap the program's
    // children. One left at its default acts in the child as it would have here.
    const int defaulted[] = { SIGPIPE, SIGXFSZ, SIGCHLD };
    for (size_t i = 0; i < sizeof defaulted / sizeof defaulted[0]; i++) {
        struct sigaction current;
        if (sigaction(defaulted[i], 0, &current) != 0) goto failed;
        if (current.sa_handler == SIG_DFL) continue;
        if (kern_exec_drop_then_default(defaulted[i]) != 0) goto failed;
    }
    if (sigprocmask(SIG_SETMASK, mask, 0) != 0) goto failed;
    step = KERN_EXEC_STEP_EXEC;
    execve(path, argv, envp);
failed:;
    int message[2] = { step, errno };
    while (write(report, message, sizeof message) < 0 && errno == EINTR) {}
    _exit(127);
}

#endif
