/*
 * Neutrino Native Runtime (runtime.c)
 *
 * Provides:
 *  - High-performance small-object allocation/deallocation (`neutrino_alloc` / `neutrino_free`)
 *      * Default: single-threaded size-classed intrusive freelist slab allocator (~2ns O(1))
 *      * -DNEUTRINO_USE_MALLOC: delegates directly to malloc/free (ideal for ASan / LSan)
 *      * -DNEUTRINO_USE_MIMALLOC: delegates to mi_malloc / mi_free_size
 *  - Length-prefixed heap strings (`neutrino_str_*`)
 *  - Linear I/O primitives (`neutrino_print_str`, `neutrino_input_str`)
 *  - Assertion failure handler (`neutrino_assert_fail`)
 */

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(NEUTRINO_USE_MIMALLOC)
#include <mimalloc.h>

void *neutrino_alloc(int64_t size) {
    size_t sz = (size > 0) ? (size_t)size : 1;
    void *p = mi_malloc(sz);
    if (!p) {
        fprintf(stderr, "neutrino: out of memory (requested %lld bytes)\n", (long long)size);
        exit(1);
    }
    return p;
}

void neutrino_free(void *ptr, int64_t size) {
    if (!ptr) return;
    size_t sz = (size > 0) ? (size_t)size : 1;
    mi_free_size(ptr, sz);
}

#elif defined(NEUTRINO_USE_MALLOC)

void *neutrino_alloc(int64_t size) {
    size_t sz = (size > 0) ? (size_t)size : 1;
    void *p = malloc(sz);
    if (!p) {
        fprintf(stderr, "neutrino: out of memory (requested %lld bytes)\n", (long long)size);
        exit(1);
    }
    return p;
}

void neutrino_free(void *ptr, int64_t size) {
    (void)size;
    free(ptr);
}

#else
/* Default: intrusive size-classed freelist slab allocator for rapid small allocs. */

#define NUM_CLASSES 12
#define SLAB_BYTES 65536

static const size_t CLASS_SIZES[NUM_CLASSES] = {
    8, 16, 24, 32, 48, 64, 96, 128, 192, 256, 384, 512
};

static void *free_lists[NUM_CLASSES];

static inline int size_class(size_t sz) {
    if (sz <= 32) {
        if (sz <= 8)  return 0;
        if (sz <= 16) return 1;
        if (sz <= 24) return 2;
        return 3;
    }
    if (sz <= 128) {
        if (sz <= 48) return 4;
        if (sz <= 64) return 5;
        if (sz <= 96) return 6;
        return 7;
    }
    if (sz <= 512) {
        if (sz <= 192) return 8;
        if (sz <= 256) return 9;
        if (sz <= 384) return 10;
        return 11;
    }
    return -1;
}

static void refill_class(int cls) {
    size_t slot = CLASS_SIZES[cls];
    size_t count = SLAB_BYTES / slot;
    char *slab = (char *)malloc(slot * count);
    if (!slab) {
        fprintf(stderr, "neutrino: slab allocation failed (%zu bytes)\n", slot * count);
        exit(1);
    }
    void *head = free_lists[cls];
    for (size_t i = 0; i < count; i++) {
        void *node = slab + i * slot;
        *(void **)node = head;
        head = node;
    }
    free_lists[cls] = head;
}

void *neutrino_alloc(int64_t size) {
    size_t sz = (size > 0) ? (size_t)size : 1;
    int cls = size_class(sz);
    if (cls < 0) {
        void *p = malloc(sz);
        if (!p) {
            fprintf(stderr, "neutrino: out of memory (requested %lld bytes)\n", (long long)size);
            exit(1);
        }
        return p;
    }
    if (!free_lists[cls]) {
        refill_class(cls);
    }
    void *p = free_lists[cls];
    free_lists[cls] = *(void **)p;
    return p;
}

void neutrino_free(void *ptr, int64_t size) {
    if (!ptr) return;
    size_t sz = (size > 0) ? (size_t)size : 1;
    int cls = size_class(sz);
    if (cls < 0) {
        free(ptr);
        return;
    }
    *(void **)ptr = free_lists[cls];
    free_lists[cls] = ptr;
}

#endif

/* =========================================================================
 * Length-prefixed owned strings: single allocation of (8 + len + 1) bytes.
 * ========================================================================= */

typedef struct {
    int64_t len;
    char data[];
} NeutrinoStr;

static inline int64_t str_alloc_size(int64_t len) {
    return (int64_t)sizeof(NeutrinoStr) + len + 1;
}

void *neutrino_str_lit(const char *cstr, int64_t len) {
    NeutrinoStr *s = (NeutrinoStr *)neutrino_alloc(str_alloc_size(len));
    s->len = len;
    if (len > 0) {
        memcpy(s->data, cstr, (size_t)len);
    }
    s->data[len] = '\0';
    return (void *)s;
}

int64_t neutrino_str_len(const void *ptr) {
    const NeutrinoStr *s = (const NeutrinoStr *)ptr;
    return s->len;
}

int8_t neutrino_str_eq(const void *a_ptr, const void *b_ptr) {
    const NeutrinoStr *a = (const NeutrinoStr *)a_ptr;
    const NeutrinoStr *b = (const NeutrinoStr *)b_ptr;
    if (a->len != b->len) return 0;
    if (a->len == 0) return 1;
    return memcmp(a->data, b->data, (size_t)a->len) == 0 ? 1 : 0;
}

int64_t neutrino_str_free(void *ptr) {
    if (!ptr) return 0;
    NeutrinoStr *s = (NeutrinoStr *)ptr;
    int64_t sz = str_alloc_size(s->len);
    neutrino_free(ptr, sz);
    return 0;
}

int64_t neutrino_str_cmp(void *a_ptr, void *b_ptr) {
    NeutrinoStr *a = (NeutrinoStr *)a_ptr;
    NeutrinoStr *b = (NeutrinoStr *)b_ptr;
    int64_t min_len = (a->len < b->len) ? a->len : b->len;
    int cmp = (min_len > 0) ? memcmp(a->data, b->data, (size_t)min_len) : 0;
    int64_t res = (cmp != 0) ? (int64_t)cmp : (a->len - b->len);
    neutrino_str_free(a_ptr);
    neutrino_str_free(b_ptr);
    return res;
}

void *neutrino_str_concat(void *a_ptr, void *b_ptr) {
    NeutrinoStr *a = (NeutrinoStr *)a_ptr;
    NeutrinoStr *b = (NeutrinoStr *)b_ptr;
    int64_t total = a->len + b->len;
    NeutrinoStr *out = (NeutrinoStr *)neutrino_alloc(str_alloc_size(total));
    out->len = total;
    if (a->len > 0) memcpy(out->data, a->data, (size_t)a->len);
    if (b->len > 0) memcpy(out->data + a->len, b->data, (size_t)b->len);
    out->data[total] = '\0';
    neutrino_str_free(a_ptr);
    neutrino_str_free(b_ptr);
    return (void *)out;
}

/* =========================================================================
 * I/O and assertions
 * ========================================================================= */

void neutrino_print_str(void *ptr) {
    NeutrinoStr *s = (NeutrinoStr *)ptr;
    if (s->len > 0) {
        fwrite(s->data, 1, (size_t)s->len, stdout);
    }
    fputc('\n', stdout);
    fflush(stdout);
    neutrino_str_free(ptr);
}

void neutrino_write_str(void *ptr) {
    NeutrinoStr *s = (NeutrinoStr *)ptr;
    if (s->len > 0) {
        fwrite(s->data, 1, (size_t)s->len, stdout);
    }
    fflush(stdout);
    neutrino_str_free(ptr);
}

void *neutrino_i64_to_str(int64_t n) {
    char buf[32];
    int len = snprintf(buf, sizeof(buf), "%lld", (long long)n);
    return neutrino_str_lit(buf, (int64_t)(len > 0 ? len : 0));
}

void *neutrino_f64_to_str(double x) {
    char buf[64];
    int len = snprintf(buf, sizeof(buf), "%g", x);
    return neutrino_str_lit(buf, (int64_t)(len > 0 ? len : 0));
}

void *neutrino_input_str(void) {
    size_t cap = 64;
    size_t len = 0;
    char *buf = (char *)malloc(cap);
    if (!buf) {
        fprintf(stderr, "neutrino: out of memory reading input\n");
        exit(1);
    }
    int ch;
    int got_any = 0;
    while ((ch = fgetc(stdin)) != EOF) {
        got_any = 1;
        if (ch == '\n') break;
        if (len + 1 >= cap) {
            cap *= 2;
            char *nb = (char *)realloc(buf, cap);
            if (!nb) {
                free(buf);
                fprintf(stderr, "neutrino: out of memory reading input\n");
                exit(1);
            }
            buf = nb;
        }
        buf[len++] = (char)ch;
    }
    if (!got_any) {
        free(buf);
        return NULL;
    }
    if (len > 0 && buf[len - 1] == '\r') {
        len--;
    }
    void *res = neutrino_str_lit(buf, (int64_t)len);
    free(buf);
    return res;
}

void neutrino_assert_fail(int64_t idx) {
    fprintf(stderr, "Neutrino assertion #%lld failed!\n", (long long)idx);
    exit(1);
}

/* =========================================================================
 * Length-prefixed contiguous linear arrays: [ int64_t len | T data[len] ]
 * ========================================================================= */

void *neutrino_arr_alloc(int64_t len, int64_t elem_size) {
    if (len < 0) {
        fprintf(stderr, "Neutrino array allocation failed: negative length %lld\n",
                (long long)len);
        exit(1);
    }
    if (elem_size > 0 && (uint64_t)len > (UINT64_MAX - (uint64_t)sizeof(int64_t)) / (uint64_t)elem_size) {
        fprintf(stderr, "Neutrino array allocation overflow (length %lld)\n",
                (long long)len);
        exit(1);
    }
    int64_t total = (int64_t)sizeof(int64_t) + len * elem_size;
    void *p = neutrino_alloc(total);
    *(int64_t *)p = len;
    return p;
}

void neutrino_arr_free(void *ptr, int64_t elem_size) {
    if (!ptr) return;
    int64_t len = *(int64_t *)ptr;
    int64_t total = (int64_t)sizeof(int64_t) + len * elem_size;
    neutrino_free(ptr, total);
}

void neutrino_arr_oob(int64_t idx, int64_t len) {
    fprintf(stderr, "Neutrino array index out of bounds: index %lld, length %lld\n",
            (long long)idx, (long long)len);
    exit(1);
}
