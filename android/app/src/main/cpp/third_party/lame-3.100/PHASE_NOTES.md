# LAME 3.100 (MP3 encoder)

Unmodified source from the official LAME 3.100 release
(lame-3.100.tar.gz, SHA-256 ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e,
https://lame.sourceforge.io). Only the encoder library (`libmp3lame/*`, `include/lame.h`) and
its licence files are included.

LAME is licensed under the GNU LGPL (see `COPYING`). To comply, Phase builds it as a
**separate shared library** (`libmp3lame.so`) that the app loads dynamically, ships its
licence in the in-app licences screen, and points users to this exact source. Users may
replace `libmp3lame.so` with their own build of LAME.
