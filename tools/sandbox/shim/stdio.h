#include <stdarg.h>
#include <stddef.h>
typedef struct FILE FILE; /* jni.h includes this header */
FILE *fopen(const char *, const char *);
size_t fread(void *, size_t, size_t, FILE *);
size_t fwrite(const void *, size_t, size_t, FILE *);
int fclose(FILE *);
int rename(const char *, const char *);
int remove(const char *);
