/* H30NG SKY MCU firmware: app behind the Skydroid bootloader (0x08000000-0x08001FFF, never touched).
   Ends before the H30NG settings pages (0x0800CC00, 0x0800D000); stock pages 0x0800D400.. are read only. */
MEMORY {
  FLASH (rx)  : ORIGIN = 0x08002000, LENGTH = 0xAC00   /* up to the settings pages 0x0800CC00 / 0x0800D000 */
  RAM   (rwx) : ORIGIN = 0x20000000, LENGTH = 8K
}
_estack = ORIGIN(RAM) + LENGTH(RAM);
SECTIONS {
  .text : {
    KEEP(*(.vectors))
    *(.text*) *(.rodata*)
    . = ALIGN(4);
  } > FLASH
  _sidata = LOADADDR(.data);
  .data : { _sdata = .; *(.data*) . = ALIGN(4); _edata = .; } > RAM AT > FLASH
  .bss (NOLOAD) : { _sbss = .; *(.bss*) *(COMMON) . = ALIGN(4); _ebss = .; } > RAM
  /DISCARD/ : { *(.ARM.*) *(.comment) }
}
