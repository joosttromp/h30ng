#!/bin/sh
# Build the H30NG SKY MCU firmware + run the host tests and the unicorn check.
# Output: out/h30ng-mcu-<ver>.bin (+ .elf, .lst, SHA256SUMS)
set -e
cd "$(dirname "$0")"
mkdir -p out
VER=$(sed -n 's/^#define FW_MAJOR \([0-9]*\)/\1/p' src/main.c).$(sed -n 's/^#define FW_MINOR \([0-9]*\)/\1/p' src/main.c)
N=out/h30ng-mcu-$VER
arm-none-eabi-gcc -mcpu=cortex-m3 -mthumb -Os -g -std=c11 -ffreestanding -nostdlib -fno-common \
  -ffunction-sections -fdata-sections -Wall -Wextra -Werror \
  -T link.ld -Wl,--gc-sections -Wl,-Map,$N.map -o $N.elf src/startup.c src/main.c src/proto.c src/map.c src/flash.c src/inputs.c src/crsf.c src/config.c src/telem.c
arm-none-eabi-objcopy -O binary $N.elf $N.bin
arm-none-eabi-objdump -d $N.elf > $N.lst
arm-none-eabi-size $N.elf
# host tests (pure logic)
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_proto test/test_proto.c src/proto.c
./out/test_proto
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_map test/test_map.c src/map.c
./out/test_map
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_inputs test/test_inputs.c src/inputs.c src/map.c src/config.c
./out/test_inputs
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_crsf test/test_crsf.c src/crsf.c -lm
./out/test_crsf
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_config test/test_config.c src/config.c src/inputs.c src/map.c
./out/test_config
gcc -O1 -Wall -Wextra -Werror -fsanitize=address,undefined -Isrc -o out/test_telem test/test_telem.c src/telem.c src/crsf.c
./out/test_telem
# whole image in unicorn
${EMU_PYTHON:-$HOME/h30/tools/emu-venv/bin/python} -I emu/emu_run.py $N.elf $N.bin
(cd out && sha256sum h30ng-mcu-*.bin > SHA256SUMS)
echo "built $N.bin"
