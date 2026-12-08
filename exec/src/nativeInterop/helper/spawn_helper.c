// kern's spawn helper, which the JVM starts in place of a program: it reads the start from the socket its second
// argument names, then becomes the program through the same child code as kern's Linux start, sending its own pidfd
// back first. A program of its own, so the async-signal-safe rule of a forked child does not bind its reading.
#include "kern_exec_child.h"
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// SpawnHelperProtocol.kt holds the same values for the JVM side, and SpawnHelperProtocolJvmTest checks they agree.
#define KERN_EXEC_HELPER_PROTOCOL "2"
#define KERN_EXEC_HELPER_REFUSED 2
#define KERN_EXEC_NEW_SESSION 1
#define KERN_EXEC_HAS_DIRECTORY 2
#define KERN_EXEC_MESSAGE_BYTES 65536
#define KERN_EXEC_REFUSAL_BYTES 512
#define QUOTED(x) #x
#define TEXT_OF(x) QUOTED(x)

// The socket the start comes on, once known; -1 before.
static int request_socket = -1;

// Sends why on the socket, as KERN_EXEC_HELPER_REFUSED and then the reason, so it never lands on the child's stderr;
// only a helper run without kern's socket says it on stderr.
static void refuse(const char *why, const char *asked) {
    char message[KERN_EXEC_REFUSAL_BYTES];
    message[0] = KERN_EXEC_HELPER_REFUSED;
    int length = snprintf(message + 1, sizeof message - 1, "%s%s", why, asked != NULL ? asked : "null");
    if (length < 0) length = 0;
    if ((size_t) length > sizeof message - 2) length = (int) sizeof message - 2;
    ssize_t sent = -1;
    if (request_socket >= 0) {
        do {
            sent = send(request_socket, message, (size_t) length + 1, MSG_NOSIGNAL);
        } while (sent < 0 && errno == EINTR);
    }
    if (sent < 0) fprintf(stderr, "kern spawn helper: %s\n", message + 1);
    exit(KERN_EXEC_HELPER_REFUSED);
}

// Reads the request on socket: its length, then its messages until that many bytes came. Exits on a broken one.
static unsigned char *read_request(int socket, size_t *size) {
    unsigned char *bytes = NULL;
    size_t have = 0;
    size_t expected = SIZE_MAX;
    unsigned char chunk[KERN_EXEC_MESSAGE_BYTES];
    while (expected == SIZE_MAX || have < expected + 4) {
        struct iovec vector = { chunk, sizeof chunk };
        struct msghdr message = { 0 };
        message.msg_iov = &vector;
        message.msg_iovlen = 1;
        ssize_t got = recvmsg(socket, &message, 0);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) refuse("the request broke off", "");
        // A longer message is cut to the buffer without an error, and its rest is lost.
        if (message.msg_flags & MSG_TRUNC) {
            refuse("a message of the request is longer than " TEXT_OF(KERN_EXEC_MESSAGE_BYTES) " bytes", "");
        }
        bytes = realloc(bytes, have + (size_t) got);
        if (bytes == NULL) refuse("no memory for the request", "");
        memcpy(bytes + have, chunk, (size_t) got);
        have += (size_t) got;
        if (expected == SIZE_MAX && have >= 4) {
            expected = (size_t) bytes[0] | (size_t) bytes[1] << 8 | (size_t) bytes[2] << 16 | (size_t) bytes[3] << 24;
        }
    }
    *size = have;
    return bytes;
}

// Reads little-endian ints and length-prefixed fields from a request in turn.
struct reading {
    unsigned char *bytes;
    size_t size;
    size_t at;
};

static unsigned int read_int(struct reading *reading) {
    if (reading->at + 4 > reading->size) refuse("the request is cut short", "");
    unsigned char *b = reading->bytes + reading->at;
    reading->at += 4;
    return (unsigned int) b[0] | (unsigned int) b[1] << 8 | (unsigned int) b[2] << 16 | (unsigned int) b[3] << 24;
}

// The next field as a NUL-terminated copy.
static char *read_field(struct reading *reading) {
    size_t length = read_int(reading);
    if (reading->at + length > reading->size) refuse("the request is cut short", "");
    char *field = malloc(length + 1);
    if (field == NULL) refuse("no memory for the request", "");
    memcpy(field, reading->bytes + reading->at, length);
    field[length] = 0;
    reading->at += length;
    return field;
}

// The next count of fields as a null-terminated array.
static char **read_fields(struct reading *reading) {
    unsigned int count = read_int(reading);
    char **fields = calloc((size_t) count + 1, sizeof(char *));
    if (fields == NULL) refuse("no memory for the request", "");
    for (unsigned int i = 0; i < count; i++) fields[i] = read_field(reading);
    return fields;
}

int main(int argc, char **argv) {
    char *end = NULL;
    long socket = argc == 3 ? strtol(argv[2], &end, 10) : -1;
    if (argc == 3 && end != argv[2] && *end == 0 && socket >= 0 && socket <= INT_MAX) request_socket = (int) socket;
    if (argc != 3 || strcmp(argv[1], KERN_EXEC_HELPER_PROTOCOL) != 0) {
        refuse("speaks protocol " KERN_EXEC_HELPER_PROTOCOL ", asked for ", argc > 1 ? argv[1] : NULL);
    }
    if (request_socket < 0) refuse("no socket in ", argv[2]);
    size_t size = 0;
    struct reading reading = { read_request(request_socket, &size), size, 4 };
    unsigned int flags = read_int(&reading);
    char *program = read_field(&reading);
    char *directory = flags & KERN_EXEC_HAS_DIRECTORY ? read_field(&reading) : NULL;
    char **arguments = read_fields(&reading);
    char **environment = read_fields(&reading);
    // Kept open until the program runs, for the pidfd and a failure; closed by the exec itself.
    fcntl(request_socket, F_SETFD, FD_CLOEXEC);
    // The mask of the JVM thread that started this helper, but for SIGQUIT, which HotSpot blocks in every Java thread
    // for its own thread dumps: no caller chose that block.
    sigset_t mask;
    sigprocmask(SIG_SETMASK, 0, &mask);
    sigdelset(&mask, SIGQUIT);
    kern_exec_child(program, arguments, environment, directory, 0, 1, 2, request_socket, request_socket,
                    kern_exec_fd_limit(), flags & KERN_EXEC_NEW_SESSION ? 1 : 0, &mask);
    return 127;
}
