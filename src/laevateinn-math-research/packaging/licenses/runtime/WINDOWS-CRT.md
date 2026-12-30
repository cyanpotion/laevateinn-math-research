# Windows x64 C++ runtime files

Microsoft® Visual Studio®

© Microsoft Corporation. All rights reserved.

The table uses the file versions embedded in the Windows binaries. Each path starts at the Windows distribution root.

| File | File version | SHA-256 |
| --- | --- | --- |
| runtime/java/bin/msvcp140.dll | 14.40.33810.0 | a4c2229bdc2a2a630acdc095b4d86008e5c3e3bc7773174354f3da4f5beb9cde |
| runtime/java/bin/vcruntime140.dll | 14.40.33810.0 | 02c6aa0e6e624411a9f19b0360a7865ab15908e26024510e5c38a9c08362c35a |
| runtime/java/bin/vcruntime140_1.dll | 14.40.33810.0 | 7dd9aa02e271c68ca6d5f18d651d23a15d7259715af43326578f7dde27f37637 |
| runtime/codex/0.180.0/codex-resources/voice/bin/vcruntime140.dll | 14.50.35719.0 | 184146852727a9db4eea06178716bec3cdbb1015c911f6b0f915b184ad7775b2 |

## Eclipse Temurin 25.0.5.1+2

The three files under runtime/java/bin match the copies under bin in the Windows x64 Temurin JDK used for this release. The Java source kit Temurin-25.0.5.1+2-sources.zip includes ORIGINS.txt and the Windows JDK release metadata. The recorded SHA-256 of the [Temurin Windows JDK archive](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk_x64_windows_hotspot_25.0.5.1_2.zip) is 849d380ab0a64d9098e7d3a2de28beb73841c3b255c8284f019ccd8748c5eb5b.

Microsoft lists the [14.40 toolset](https://learn.microsoft.com/en-us/cpp/overview/compiler-versions?view=msvc-170) with Visual Studio 2022 version 17.10. See [Visual Studio 2022 redistribution information](https://learn.microsoft.com/en-us/visualstudio/releases/2022/redistribution) and [Redistributing Visual C++ files](https://learn.microsoft.com/en-us/cpp/windows/redistributing-visual-cpp-files?view=msvc-170).

## Codex 0.180.0 native voice libraries

The voice runtime carries a separate copy of vcruntime140.dll. The upstream records for that copy are runtime/codex/0.180.0/codex-resources/voice/NOTICE.md and windows-crt.json in the same directory. The x86_64-pc-windows-msvc entry identifies the voice runtime DLL by digest and gives its origin.
