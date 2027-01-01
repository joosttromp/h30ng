# Third-party components

| Component | Use | Licence |
|---|---|---|
| Magisk 26.1 (init component, `magisk64`, certificate) | start of the services in the boot patch | GPL-3.0 |
| Dropbear 2025.88, with LibTomCrypt and LibTomMath | SSH server | MIT-style; public domain |
| Lua 5.3.6 | Lua host | MIT |
| Kotlin standard library | app | Apache-2.0 |
| `/init` of the original system (Android Open Source Project) | packages for the first installation | Apache-2.0 |
| GNU C Library | statically linked in the helper programs | LGPL-2.1 |
| lwIP 2.2.1 | network functions of the air unit firmware | BSD-3-Clause |
| Inter, Space Grotesk | fonts | SIL OFL 1.1 |

## Acknowledgements

No code of these projects is included in H30NG. It would not exist in this form without them.

### Honorable mentions

| Project | For |
|---|---|
| **[Team BlackSheep (TBS)](https://github.com/tbs-fpv/tbs-crsf-spec)** | creating the CRSF protocol and publishing its specification. Sticks, telemetry and configuration menus all use it |
| **[ExpressLRS](https://github.com/ExpressLRS/ExpressLRS)**, its developers and community | the open-source radio system that works with the H30 on the trainer jack, and its Lua script |
| **[OlliW](https://github.com/olliw42)**, author of **[mLRS](https://github.com/olliw42/mLRS)** | the open-source radio system that carries sticks and full MAVLink over one link, and its Lua script |

### Further projects

| Project | Contribution |
|---|---|
| [EdgeTX](https://github.com/EdgeTX/edgetx) | the script interface that the Lua host reproduces |
| [ArduPilot](https://github.com/ArduPilot/ardupilot) | passthrough telemetry over CRSF; flight controller firmware used for the tests |

## Downloaded separately

The following are downloaded by the user or the app and are not distributed with H30NG:

| Component | Source | Licence |
|---|---|---|
| ExpressLRS Lua script | ExpressLRS project on GitHub | GPL-3.0 |
| mLRS Lua script | mLRS project on GitHub | GPL-3.0 |
| Debian | official container image | various |

H30NG itself is licensed under the [GNU General Public License, version 3](LICENSE) or later. The app shows all licence texts under **System > H30NG components > Licences**.

H30NG contains no radio firmware, no stick firmware, no air unit firmware and no complete system image of the manufacturer.

Skydroid, Qualcomm, ExpressLRS, mLRS, Magisk, Velocidrone and other names are the property of their respective owners and are used for identification only.
