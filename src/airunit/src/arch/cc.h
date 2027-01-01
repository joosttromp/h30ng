// lwIP: compiler things. GCC and newlib give the rest
#ifndef CC_H
#define CC_H
#include <stdint.h>
#define LWIP_PLATFORM_DIAG(x)
#define LWIP_PLATFORM_ASSERT(x)
#define LWIP_RAND() lwip_random()
uint32_t lwip_random(void);
#endif
