#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <unistd.h>

typedef int (*fcntl_fn)(int, int, ...);
typedef int (*close_fn)(int);

static _Atomic int stdout_getfl_calls = 0;

static int injected_fcntl(int fd, int command, fcntl_fn real_fcntl) {
  if (fd == STDOUT_FILENO && command == F_GETFL &&
      getenv("BUDDY_INJECT_RESETSTDIO_CLOSE") != NULL) {
    int call = atomic_fetch_add(&stdout_getfl_calls, 1) + 1;
    if (call == 2) {
      close_fn real_close = (close_fn)dlsym(RTLD_NEXT, "close");
      if (real_close == NULL || real_close(STDOUT_FILENO) != 0) {
        errno = EIO;
        return -1;
      }
    }
  }

  return real_fcntl(fd, command);
}

int fcntl64(int fd, int command, ...) {
  static fcntl_fn real_fcntl;
  if (real_fcntl == NULL)
    real_fcntl = (fcntl_fn)dlsym(RTLD_NEXT, "fcntl64");
  if (real_fcntl == NULL)
    real_fcntl = (fcntl_fn)dlsym(RTLD_NEXT, "fcntl");
  if (real_fcntl == NULL) {
    errno = ENOSYS;
    return -1;
  }

  if (command == F_GETFL)
    return injected_fcntl(fd, command, real_fcntl);

  va_list args;
  va_start(args, command);
  int argument = va_arg(args, int);
  va_end(args);
  return real_fcntl(fd, command, argument);
}

int fcntl(int fd, int command, ...) {
  static fcntl_fn real_fcntl;
  if (real_fcntl == NULL)
    real_fcntl = (fcntl_fn)dlsym(RTLD_NEXT, "fcntl");
  if (real_fcntl == NULL) {
    errno = ENOSYS;
    return -1;
  }

  if (command == F_GETFL)
    return injected_fcntl(fd, command, real_fcntl);

  va_list args;
  va_start(args, command);
  int argument = va_arg(args, int);
  va_end(args);
  return real_fcntl(fd, command, argument);
}
