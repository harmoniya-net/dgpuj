/*
 * dgpuj: run `java` on the discrete GPU.
 *
 *   dgpuj <java> <whatever java takes>
 *
 * <java> is a path to a java, or `java` for the one on PATH.
 *
 * Windows picks the GPU by the executable of the process that draws, so on
 * Windows dgpuj is that process: it exports the driver hints and launches the
 * JVM itself, as javaw.exe does. Elsewhere the hint is in the environment, so
 * dgpuj sets it and execs java.
 */

#ifdef _WIN32

/*
 * No C runtime, which keeps the exe under one TCP packet: jli.dll allocates,
 * splits the command line and launches. If <java> has no jli.dll, dgpuj
 * exits with 1 and no message.
 */

typedef unsigned long DWORD;
typedef void *HANDLE;
#define IMPORT __declspec(dllimport)

IMPORT char *GetCommandLineA(void);
IMPORT int SetDllDirectoryA(const char *);
IMPORT HANDLE LoadLibraryA(const char *);
IMPORT void *GetProcAddress(HANDLE, const char *);
IMPORT void ExitProcess(unsigned);

/* Read by NVIDIA Optimus and AMD PowerXpress from the exe's exports. */
__declspec(dllexport) DWORD NvOptimusEnablement = 1;
__declspec(dllexport) DWORD AmdPowerXpressRequestHighPerformance = 1;

#define PATH 260

/* An entry of JLI_GetStdArgs. */
typedef struct { char *arg; char has_wildcard; } StdArg;

typedef int (*JliLaunch)(int, char **, int, const char **, int, const char **,
                         const char *, const char *, const char *, const char *,
                         unsigned char, unsigned char, unsigned char, int);

static void put(char *to, const char *from)
{
    while ((*to++ = *from++))
        ;
}

void entry(void)
{
    static const char java[] = "java";
    /* <java>, with room for `\jli.dll` in place of its file name. */
    char bin[PATH + 16];
    char *line = GetCommandLineA(), *c = line, *word, *end = bin, *name = bin;
    char stop, **argv;
    HANDLE jli;
    StdArg *args;
    int argc, i;

    /* Skip dgpuj's own name. */
    stop = *c == '"' ? '"' : ' ';
    do c++; while (*c && *c != stop);
    if (*c) c++;
    while (*c == ' ') c++;
    word = c;

    /* Copy <java> with `\` for `/`, noting where its directory ends. */
    stop = *c == '"' ? (c++, '"') : ' ';
    while (*c && *c != stop && end < bin + PATH) {
        char ch = *c++;
        if (ch == '/') ch = '\\';
        if (ch == '\\') name = end;
        *end++ = ch;
    }
    if (*c == '"') c++;

    /* Cut <java> from the command line, or jli.dll takes it for the main
     * class. */
    put(word, c);

    /* The JDK's DLLs load each other by bare name: search its bin first, or
     * another Java on PATH lends its own. For a bare `java` this is "", the
     * default search, which starts beside dgpuj (where Java 8 needs it). */
    *name = 0;
    SetDllDirectoryA(bin);
    put(name, &"\\jli.dll"[name == bin]);
    jli = LoadLibraryA(bin);
    if (!jli)
        ExitProcess(1);

    /* argv as java.exe builds it. */
    ((void (*)(char *))GetProcAddress(jli, "JLI_CmdToArgs"))(line);
    argc = ((int (*)(void))GetProcAddress(jli, "JLI_GetStdArgc"))();
    args = ((StdArg *(*)(void))GetProcAddress(jli, "JLI_GetStdArgs"))();
    argv = ((char **(*)(unsigned long long))GetProcAddress(jli, "JLI_MemAlloc"))(
        (argc + 1) * sizeof *argv);
    for (i = 0; i < argc; i++)
        argv[i] = args[i].arg;
    argv[argc] = 0;

    /* As javaw.exe: class path wildcards expanded, and launch errors in a
     * message box, there being no console. */
    ExitProcess(((JliLaunch)GetProcAddress(jli, "JLI_Launch"))(
        argc, argv, 0, 0, 0, 0, java, java, java, java, 0, 1, 1, 0));
}

#else /* Linux and macOS */

#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

int main(int argc, char **argv)
{
    if (argc < 2) {
        fputs("usage: dgpuj <java> <whatever java takes>\n", stderr);
        return 2;
    }

#ifdef __linux__
    /* NVIDIA PRIME render offload, only with the NVIDIA driver loaded (without
     * it GL breaks), and never over the caller's values. */
    if (access("/proc/driver/nvidia/version", F_OK) == 0) {
        setenv("__NV_PRIME_RENDER_OFFLOAD", "1", 0);
        setenv("__GLX_VENDOR_LIBRARY_NAME", "nvidia", 0);
        setenv("__VK_LAYER_NV_optimus", "NVIDIA_only", 0);
    }
#endif

    execvp(argv[1], argv + 1);
    perror(argv[1]);
    return 1;
}

#endif
