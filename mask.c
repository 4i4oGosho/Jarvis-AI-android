/* The processor of his phone has no SVE (Qualcomm leaves it switched off); this hides it from whoever asks. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <stdarg.h>
#include <fcntl.h>
#include <sys/auxv.h>
static unsigned long mask(unsigned long t, unsigned long v) {
  if (t == 16) v &= ~(1ul << 22);                                    /* HWCAP_SVE */
  if (t == 26) v &= ~((1ul<<1)|(1ul<<2)|(1ul<<3)|(1ul<<4)|(1ul<<5)|(1ul<<6)|(1ul<<9)|(1ul<<10)|(1ul<<11)|(1ul<<12)|(1ul<<36)); /* SVE2, SVEAES.., SVEI8MM, SVEF32MM, SVEF64MM, SVEBF16 */
  return v;
}
unsigned long getauxval(unsigned long t) {
  static unsigned long (*real)(unsigned long); if (!real) real = dlsym(RTLD_NEXT, "getauxval");
  return mask(t, real(t));
}
