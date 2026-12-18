# Third-Party Notices

OpenIR itself is released under the MIT License (see `LICENSE`). OpenIR's own source code is original; no
third-party source code was copied into it. The binaries we distribute (Windows installer, Linux `.deb` /
`.AppImage`, Android APK) do include the third-party components below, each under its own license. This file is
shipped inside every desktop package and next to every release download.

**OpenIR does not ship GPL-licensed code.** FFmpeg is the LGPL-only Bytedeco build (the `-gpl` artifacts, which
contain `libx264`, are not used; the build fails if one appears on the desktop classpath). H.264 recording uses
OpenH264 (BSD-2-Clause). If OpenH264 is unavailable the recorder falls back to Motion-JPEG.

| Component | Where it is used | License |
|---|---|---|
| FFmpeg (libavcodec, libavformat, libavutil, libswscale, libswresample, libavfilter, libavdevice) | Desktop recording and webcam Picture-in-Picture | LGPL-3.0-or-later |
| OpenH264 | H.264 encoder inside the FFmpeg build | BSD-2-Clause (+ Cisco patent terms, see below) |
| JavaCV, JavaCPP, Bytedeco FFmpeg presets | Java bindings and native packaging for FFmpeg | Apache-2.0 |
| usb4java | Desktop USB access | Apache-2.0 |
| libusb-1.0 (bundled in usb4java natives) | Desktop USB access | LGPL-2.1-or-later |
| libwdi / `wdi-simple.exe` | Windows installer and USB driver helper (WinUSB binding) | LGPL-3.0 |
| Compose Multiplatform, Kotlin standard library | UI and language runtime | Apache-2.0 |
| kotlinx.coroutines, kotlinx-datetime | Concurrency, time | Apache-2.0 |
| Multiplatform Settings (Russell Wolf) | Settings persistence | Apache-2.0 |
| FileKit | Desktop folder / file pickers | Apache-2.0 |
| AndroidX (Activity, DocumentFile, Lifecycle, Collection, Annotation, ...) | Android target | Apache-2.0 |
| Inferno / Viridis colormaps (matplotlib; Stéfan van der Walt, Nathaniel Smith, Eric Firing for Viridis) | Palette design reference (re-created from colour stops) | CC0-1.0 (public domain) |
| Magma / Plasma colormaps (matplotlib; Stéfan van der Walt, Nathaniel Smith) | Baked 256-entry palette tables | CC0-1.0 (public domain) |
| Cividis colormap (Jamie R. Nuñez, Christopher R. Anderton, Ryan S. Renslow; Battelle Memorial Institute) | Baked 256-entry palette table | BSD-style Battelle license (see below) |
| Turbo colormap (Anton Mikhailov, Google LLC) | Baked 256-entry palette table | Apache-2.0 |

---

## FFmpeg (LGPL-3.0-or-later)

Copyright (c) the FFmpeg developers. https://ffmpeg.org

OpenH264 is the only H.264 encoder used. The bundled build is configured with `--enable-version3` and without
`--enable-gpl` / `--enable-nonfree` (its `libavcodec` reports "LGPL version 3 or later"). The FFmpeg libraries ship
as separate shared libraries (`.so` / `.dll`) inside the application's `app` folder (extracted from the Bytedeco
`org.bytedeco:ffmpeg` jars), so you may replace them with your own build of FFmpeg that is
ABI-compatible with the Bytedeco 7.1 presets.

**Source code:** the corresponding FFmpeg source and the build scripts used for these binaries are public:
- FFmpeg: https://ffmpeg.org/releases/ (version 7.1)
- Bytedeco build recipes and exact configuration: https://github.com/bytedeco/javacpp-presets/tree/master/ffmpeg
  (release 1.5.11)

On request (open an issue at https://github.com/alexp1289/openir-dev/issues) we will provide the same source,
for at least three years after the last distribution of a binary containing it. License text:
https://www.gnu.org/licenses/lgpl-3.0.txt

The FFmpeg build statically includes further libraries, per its build configuration: libopenh264 (BSD-2-Clause),
libvpx and libwebp (BSD-3-Clause), libaom (BSD-2-Clause with the AOMedia patent license), SVT-AV1 (BSD-3-Clause-Clear
with the AOMedia patent license), libopus (BSD-3-Clause), Speex (BSD-3-Clause), LAME (LGPL-2.0-or-later),
OpenCORE AMR and VO-AMRWB (Apache-2.0), OpenSSL 3 (Apache-2.0), libsrt (MPL-2.0), libxml2 (MIT), FreeType (FTL),
zimg (WTFPL), zlib (zlib), libdrm / libxcb (MIT), and PulseAudio client library (LGPL-2.1-or-later). Their
notices are published with the Bytedeco FFmpeg jars (`META-INF` / `ffmpeg` license files).

## OpenH264 (BSD-2-Clause)

Copyright (c) 2013, Cisco Systems. All rights reserved. https://github.com/cisco/openh264

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the
following conditions are met:

* Redistributions of source code must retain the above copyright notice, this list of conditions and the following
  disclaimer.
* Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the
  following disclaimer in the documentation and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

**H.264 patent notice.** The BSD license above does not grant patent rights. Cisco pays H.264 patent royalties
only for the OpenH264 binaries that Cisco itself builds and distributes. The OpenH264 code inside the Bytedeco
FFmpeg build is compiled by Bytedeco, so that coverage does not apply to it. OpenIR is free, non-commercial
software and does not itself license H.264 patents; anyone redistributing OpenIR commercially should
obtain any H.264 patent licence they need. Users who prefer to avoid H.264 can rely on the automatic Motion-JPEG
fallback (not subject to H.264 patents). This is a notice, not legal advice.

## libusb (LGPL-2.1-or-later) and usb4java (Apache-2.0)

libusb: Copyright (c) the libusb contributors (Peter Stuge, Daniel Drake, Hans de Goede, Nathan Hjelm, and
others). Source: https://github.com/libusb/libusb. License: https://www.gnu.org/licenses/lgpl-2.1.txt
usb4java: Copyright (c) Klaus Reimer and contributors. Source: https://github.com/usb4java/usb4java.
The libusb native is a separate shared library inside the usb4java jar and can be replaced by the user.

## libwdi / wdi-simple.exe (LGPL-3.0)

Copyright (c) Pete Batard and libwdi contributors. https://github.com/pbatard/libwdi
`wdi-simple.exe` is a separate executable shipped alongside OpenIR (Windows only) and launched as its own
process; it can be replaced by the user. Source for the version we ship is available from the project above, or
from us on request. License: https://www.gnu.org/licenses/lgpl-3.0.txt

## Apache-2.0 components

JavaCV and JavaCPP (Copyright (c) Samuel Audet and contributors, https://github.com/bytedeco/javacv),
usb4java, Compose Multiplatform and the Kotlin standard library (Copyright (c) JetBrains s.r.o. and Kotlin
contributors), kotlinx.coroutines and kotlinx-datetime (Copyright (c) JetBrains s.r.o.), Multiplatform Settings
(Copyright (c) Russell Wolf), FileKit (Copyright (c) the FileKit contributors), the AndroidX libraries
(Copyright (c) The Android Open Source Project), and the Turbo colormap table (Copyright 2019 Google LLC, see "Colormap
tables" below) are licensed under the Apache License, Version 2.0:
https://www.apache.org/licenses/LICENSE-2.0

Licensed under the Apache License, Version 2.0 (the "License"); you may not use these components except in
compliance with the License. Unless required by applicable law or agreed to in writing, software distributed
under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
or implied. See the License for the specific language governing permissions and limitations under the License.

## Colormap tables

The Magma, Plasma, Cividis and Turbo colour tables in `core/BakedPalettes.kt` were generated by `tools/generate_palettes.py`
from the data distributed with matplotlib. Only numeric colour values are included; no third-party source code is.

- **Magma, Plasma** (and the Inferno / Viridis designs): Stéfan van der Walt and Nathaniel Smith, with Eric Firing for
  Viridis, released under CC0 1.0 Universal (public domain dedication): https://creativecommons.org/publicdomain/zero/1.0/
  (credit is requested by the authors but not legally required).
- **Turbo** (Copyright 2019 Google LLC): Anton Mikhailov, licensed under the Apache License, Version 2.0 (terms in the
  "Apache-2.0 components" section above; https://www.apache.org/licenses/LICENSE-2.0).
- **Cividis**: Jamie R. Nuñez, Christopher R. Anderton and Ryan S. Renslow, "Optimizing colormaps with consideration for color
  vision deficiency to enable accurate interpretation of scientific data", PLOS ONE 13(7), 2018. The colormap originates from the
  `cmaputil` project (https://github.com/pnnl/cmaputil), which is licensed as follows (reproduced as that license requires):

> Copyright (c) 2017, Battelle Memorial Institute
>
> 1. Battelle Memorial Institute (hereinafter Battelle) hereby grants permission to any person or entity lawfully obtaining a copy
> of this software and associated documentation files (hereinafter "the Software") to redistribute and use the Software in source
> and binary forms, with or without modification. Such person or entity may use, copy, modify, merge, publish, distribute,
> sublicense, and/or sell copies of the Software, and may permit others to do so, subject to the following conditions:
>
> + Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimers.
>
> + Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer
> in the documentation and/or other materials provided with the distribution.
>
> + Other than as used herein, neither the name Battelle Memorial Institute or Battelle may be used in any form whatsoever without
> the express written consent of Battelle.
>
> 2. THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING,
> BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT
> SHALL BATTELLE OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
> (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
> INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
> NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
