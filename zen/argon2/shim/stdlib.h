/* Just enough of the C library for Argon2 inside the browser (see zen_argon2.c). */
#pragma once
#include <stddef.h>
void *malloc(size_t n);
void free(void *p);
