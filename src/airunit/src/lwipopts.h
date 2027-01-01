// lwIP: what this firmware uses. One loop, no operating system, IPv4 only
#ifndef LWIPOPTS_H
#define LWIPOPTS_H
#define NO_SYS 1
#define SYS_LIGHTWEIGHT_PROT 0
#define LWIP_NOASSERT 1
#define LWIP_SOCKET 0
#define LWIP_NETCONN 0
#define LWIP_IPV6 0
#define LWIP_RAW 0
#define LWIP_STATS 0
#define IP_REASSEMBLY 0
#define IP_FRAG 0
#define MEM_ALIGNMENT 4
#define MEM_SIZE (24*1024)
#define PBUF_POOL_SIZE 10
#define PBUF_POOL_BUFSIZE 1536
#define MEMP_NUM_PBUF 16
#define MEMP_NUM_UDP_PCB 6
#define MEMP_NUM_TCP_PCB 12
#define MEMP_NUM_TCP_PCB_LISTEN 2
#define MEMP_NUM_TCP_SEG 48
#define TCP_MSS 1460
#define TCP_WND (2*TCP_MSS)
#define TCP_SND_BUF (3*TCP_MSS)
#define TCP_SND_QUEUELEN 12
#define LWIP_TCP_KEEPALIVE 1
#define LWIP_NETIF_LINK_CALLBACK 0
#define ETHARP_TABLE_SIZE 8
#endif
