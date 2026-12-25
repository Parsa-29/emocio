// Keep the VM tied to the app even if Android kills its process mid-session.
#include <signal.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 4 || prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0) != 0) return 125;
    if (getppid() != atoi(argv[1])) return 126;
    execv(argv[2], argv + 2);
    return 127;
}
