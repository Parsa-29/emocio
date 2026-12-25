#include <errno.h>

// Android apps cannot initialize io_uring. Advertise its absence to our packaged
// QEMU so it selects its ordinary poll backend without attempting that syscall.
struct io_uring;
int io_uring_queue_init(unsigned entries, struct io_uring *ring, unsigned flags) {
    return -ENOSYS;
}
