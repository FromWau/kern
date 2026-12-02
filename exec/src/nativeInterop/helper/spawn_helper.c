// kern's spawn helper, which the JVM starts in place of a program: it reads the start from the socket its second
// argument names, then becomes the program through the same child code as kern's Linux start, sending its own pidfd
// back first. A program of its own, so the async-signal-safe rule of a forked child does not bind its reading.
#include "kern_exec_child.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// SpawnHelperProtocol.kt holds the same values for the JVM side.
#define KERN_EXEC_HELPER_PROTOCOL "1"
#define KERN_EXEC_HELPER_REFUSED 2
#define KERN_EXEC_NEW_SESSION 1
#define KERN_EXEC_HAS_DIRECTORY 2
#define KERN_EXEC_MESSAGE_BYTES 65536

static void refuse(const char *why, const char *asked) {
    fprintf(stderr, "kern spawn helper: %s%s\n", why, asked != NULL ? asked : "null");
    exit(KERN_EXEC_HELPER_REFUSED);
}

// Reads the request on socket: its length, then its messages until that many bytes came. Exits on a broken one.
static unsigned char *read_request(int socket, size_t *size) {
    unsigned char *bytes = NULL;
    size_t have = 0;
    size_t expected = SIZE_MAX;
    unsigned char chunk[KERN_EXEC_MESSAGE_BYTES];
    while (expected == SIZE_MAX || have < expected + 4) {
        ssize_t got = recv(socket, chunk, sizeof chunk, 0);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) refuse("the request broke off", "");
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
    if (argc != 3 || strcmp(argv[1], KERN_EXEC_HELPER_PROTOCOL) != 0) {
        refuse("speaks protocol " KERN_EXEC_HELPER_PROTOCOL ", asked for ", argc > 1 ? argv[1] : NULL);
    }
    char *end = NULL;
    long socket = strtol(argv[2], &end, 10);
    if (end == argv[2] || *end != 0 || socket < 0) refuse("no socket in ", argv[2]);
    size_t size = 0;
    struct reading reading = { read_request((int) socket, &size), size, 4 };
    unsigned int flags = read_int(&reading);
    char *program = read_field(&reading);
    char *directory = flags & KERN_EXEC_HAS_DIRECTORY ? read_field(&reading) : NULL;
    char **arguments = read_fields(&reading);
    char **environment = read_fields(&reading);
    // Kept open until the program runs, for the pidfd and a failure; closed by the exec itself.
    fcntl((int) socket, F_SETFD, FD_CLOEXEC);
    long limit = sysconf(_SC_OPEN_MAX);
    kern_exec_child(program, arguments, environment, directory, 0, 1, 2, (int) socket, (int) socket,
                    limit > 0 ? limit : 1024, flags & KERN_EXEC_NEW_SESSION ? 1 : 0);
    return 127;
}
