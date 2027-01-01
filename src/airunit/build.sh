#!/bin/sh
# Own air unit firmware: tests of the logic on this computer, then the image for the chip (AT32F407, Cortex-M4): out/air.bin, starts at 0x08010000
set -e; cd "$(dirname "$0")"; mkdir -p out; W="-Wall -Wextra -Werror -std=gnu11 -Isrc -Ilwip/src/include"
for t in sticks settings armed; do gcc -O1 $W -fsanitize=address,undefined -o out/test_$t test/test_$t.c src/$t.c; ./out/test_$t; done
L=lwip/src; SRC="src/*.c $L/core/init.c $L/core/def.c $L/core/inet_chksum.c $L/core/ip.c $L/core/mem.c $L/core/memp.c $L/core/netif.c $L/core/pbuf.c $L/core/tcp.c $L/core/tcp_in.c $L/core/tcp_out.c $L/core/timeouts.c $L/core/udp.c $L/core/ipv4/*.c $L/netif/ethernet.c"
arm-none-eabi-gcc -mcpu=cortex-m4 -mthumb -mfpu=fpv4-sp-d16 -mfloat-abi=hard -Os -g -ffunction-sections -fdata-sections $W -nostartfiles --specs=nano.specs --specs=nosys.specs -Wl,--gc-sections -Wl,-T,air.ld -Wl,--build-id=none -Wl,--no-warn-rwx-segments -o out/air.elf $(ls $SRC)
arm-none-eabi-objcopy -O binary out/air.elf out/air.bin; arm-none-eabi-size out/air.elf; ls -l out/air.bin; sha256sum out/air.bin
