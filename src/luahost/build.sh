#!/bin/sh
# Build h30ng_lua (static aarch64; runs on the H30 and on the Pi). Lua 5.3.6 as EdgeTX, with the 5.2 bit32 library.
set -e
cd "$(dirname "$0")"
mkdir -p out
LUA=lua-5.3.6/src
SRCS=$(ls $LUA/*.c | grep -v -e '/lua\.c$' -e '/luac\.c$')
gcc -O2 -static -Wall -Werror -DLUA_COMPAT_5_2 -I$LUA -o out/h30ng_lua h30ng_lua.c $SRCS -lm
(cd out && sha256sum h30ng_lua > h30ng_lua.sha256)
echo "built out/h30ng_lua"
