/* AT32F407RC: our part of the flash (Skydroid's bootloader before it, settings after it) and the first 96 KB of RAM, there in every memory setting of the chip */
MEMORY { FLASH (rx) : ORIGIN = 0x08010000, LENGTH = 186K  RAM (rwx) : ORIGIN = 0x20000000, LENGTH = 96K }
ENTRY(start)
_stack = ORIGIN(RAM) + LENGTH(RAM);
SECTIONS {
  .text : { KEEP(*(.vectors)) KEEP(*(.id)) *(.text*) *(.rodata*) . = ALIGN(4); } > FLASH
  .ARM.exidx : { *(.ARM.exidx*) } > FLASH
  _sidata = LOADADDR(.data);
  .data : { . = ALIGN(4); _sdata = .; *(.data*) . = ALIGN(4); _edata = .; } > RAM AT > FLASH
  .bss (NOLOAD) : { . = ALIGN(4); _sbss = .; *(.bss*) *(COMMON) . = ALIGN(4); _ebss = .; end = .; } > RAM
  .stack (NOLOAD) : { . = ALIGN(8); . += 6K; } > RAM
}
