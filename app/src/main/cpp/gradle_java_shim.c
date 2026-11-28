#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

/*
 * Gradle invokes JAVA_HOME/bin/java directly for its daemon. Android mounts
 * app-private files noexec, so this tiny executable shim (extracted into the
 * app's nativeLibraryDir) forwards the invocation through Android's linker.
 */
int main(int argc, char **argv) {
    const char *real_java = getenv("BRAWLSSR_REAL_JAVA");
    if (real_java == NULL || real_java[0] == '\0') {
        fputs("Brawl SSR Java shim: BRAWLSSR_REAL_JAVA is not set\n", stderr);
        return 126;
    }

    char **forwarded = calloc((size_t)argc + 3, sizeof(char *));
    if (forwarded == NULL) {
        perror("Brawl SSR Java shim: calloc");
        return 126;
    }

    forwarded[0] = "/system/bin/linker64";
    forwarded[1] = (char *)real_java;
    forwarded[2] = (char *)real_java;
    for (int i = 1; i < argc; ++i) {
        forwarded[i + 2] = argv[i];
    }
    forwarded[argc + 2] = NULL;

    execv(forwarded[0], forwarded);
    perror("Brawl SSR Java shim: execv linker64");
    return 126;
}
