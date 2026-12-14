/* talloc.c'yi Samba'nın replace kitaplığı olmadan derlemek için en küçük karşılık. */
#ifndef _STUB_REPLACE_H
#define _STUB_REPLACE_H
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <unistd.h>
#include <errno.h>
#include <limits.h>
#include <sys/types.h>
#ifndef MIN
#define MIN(a,b) ((a)<(b)?(a):(b))
#endif
#ifndef MAX
#define MAX(a,b) ((a)>(b)?(a):(b))
#endif
#define HAVE_VA_COPY 1
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_DESTRUCTOR_ATTRIBUTE 1
#define HAVE_INTPTR_T 1
#define HAVE_GCC_VISIBILITY_ATTR 1
#define _PUBLIC_ __attribute__((visibility("default")))
#define _PRIVATE_
#endif
