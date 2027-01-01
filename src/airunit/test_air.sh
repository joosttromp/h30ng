#!/bin/sh
# The complete image in the simulated chip, in a network of its own (nothing reaches the real one)
cd "$(dirname "$0")"; exec timeout 600 unshare -rn ${EMU_PYTHON:-$HOME/h30/tools/emu-venv/bin/python} test/test_air.py "$@"
