# ProggyClean.ttf

The Windows x64 and Linux x64 versions of Laevateinn distribute ProggyClean.ttf as compressed data in the LWJGL 3.4.3 Nuklear native library. The font is credited to Tristan Grimmer, 2004 and 2005. Its [MIT license and copyright notice](ProggyClean-LICENSE.txt) accompany this file.

| Platform | Distributed native library | Byte offset of the encoded font |
| --- | --- | ---: |
| Windows x64 | `lib/lwjgl-nuklear-3.4.3-natives-windows.jar!/windows/x64/org/lwjgl/nuklear/lwjgl_nuklear.dll` | 372240 |
| Linux x64 | `lib/lwjgl-nuklear-3.4.3-natives-linux.jar!/linux/x64/org/lwjgl/nuklear/liblwjgl_nuklear.so` | 409984 |

The [LWJGL 3.4.3 Nuklear header](https://github.com/LWJGL/lwjgl3/blob/3.4.3/modules/lwjgl/nuklear/src/main/c/nuklear.h#L16354-L16453) credits the [Proggy Fonts project](https://github.com/bluescan/proggyfonts) and defines `nk_proggy_clean_ttf_compressed_data_base85`. The 11,980 bytes of Base85 text excluding the terminating NUL match both native libraries. The offsets are relative to the uncompressed native library files.

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Embedded Base85 text | 11,980 | `23d10c09af5fbc228cd7e649f32b2c49e0430293992a1db6e67b05e38671f1c1` |
| [License from the font project](https://github.com/bluescan/proggyfonts/blob/479694094055b30f09365c6b3cf2c78345719f06/LICENSE) | 1,078 | `fe61d069df303c697e04200f5f8232c2cb09dd3572f4357b323469f7d592d142` |
