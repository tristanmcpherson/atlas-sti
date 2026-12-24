/* Host-only trace adapter. The model itself has no stdio dependency. */
#include "ri.h"

#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static bool parse(const char *p, long long *out, unsigned count)
{
    for (unsigned i = 0; i < count; ++i) {
        char *end;
        errno = 0;
        long long n = strtoll(p, &end, 10);
        if (errno || end == p || (*end && !isspace((unsigned char)*end))) return false;
        if (count == 8 && i < 2) {
            if (n < 0 || n > UINT32_MAX) return false;
        } else if (n < INT32_MIN || n > INT32_MAX) {
            return false;
        }
        out[i] = n;
        p = end;
    }
    while (isspace((unsigned char)*p)) ++p;
    return *p == '\0';
}

int main(int argc, char **argv)
{
    static const char *const names[] = { "LOCKED", "QUALIFY", "READY", "WAIT", "ACTIVE" };
    long long cadence;
    if (argc != 2 || !parse(argv[1], &cadence, 1)) {
        fputs("Usage: trace N < events.txt\n", stderr);
        return 2;
    }

    ri_state state;
    ri_init(&state, (int32_t)cadence);
    char line[256];
    unsigned long number = 0;
    while (fgets(line, sizeof line, stdin)) {
        ++number;
        long long v[8];
        if ((!strchr(line, '\n') && !feof(stdin)) || !parse(line, v, 8)) {
            fprintf(stderr, "Malformed event at line %lu\n", number);
            return 2;
        }
        ri_event e = {
            (uint32_t)v[0], (uint32_t)v[1], (int32_t)v[2], (int32_t)v[3],
            (int32_t)v[4], (int32_t)v[5], (int32_t)v[6], (int32_t)v[7]
        };
        ri_result result = ri_step(&state, e);
        if (printf("%s %d\n", names[result.phase], result.omit_fuel ? 1 : 0) < 0
                || fflush(stdout)) return 1;
    }
    return ferror(stdin) ? 1 : 0;
}
