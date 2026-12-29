# OpenAL Soft 声明、源码和替换步骤

本发行包通过 LWJGL 3.4.3 提供 OpenAL Soft 音频动态库。库本身采用 GNU Library General Public License 第 2 版或后续版本，见 [COPYING](COPYING) 及[上游源文件声明](https://github.com/LWJGL-CI/openal-soft/blob/b874cc37a1ea0c094e7d369d892d37d2cda29239/al/source.cpp#L1-L18)。OpenAL cross platform audio library, Copyright (C) 1999–2007 by authors. 各源文件另列版权人和适用条款。

- 库内部分代码的声明见 [BSD-3Clause](BSD-3Clause)、[PFFFT](LICENSE-pffft)、[fmt 11.2.0](fmt-11.2.0/LICENSE)、[Microsoft GSL](gsl/LICENSE) 及其[第三方说明](gsl/ThirdPartyNotices.txt)。
- [源文件中的其他声明](SOURCE-NOTICES.txt)保留了音效、文件系统、实时调度等代码的原文。源码树另含 Android OpenSL 后端，附 [Apache 2.0](Apache-2.0.txt)。源码树中的测试和其他平台后端不一定编入本平台的库。
- 两平台均嵌入 `hrtf/Default HRTF.mhr`。[上游说明](https://github.com/LWJGL-CI/openal-soft/blob/b874cc37a1ea0c094e7d369d892d37d2cda29239/docs/hrtf.txt#L16-L17)将默认数据归于 Bill Gardner 和 Keith Martin 的 [KEMAR 测量](https://sound.media.mit.edu/resources/KEMAR.html)，Copyright 1994 by the MIT Media Laboratory，见[原始说明](KEMAR-README.txt)。
- [声明来源和摘要](SOURCES.tsv)列出文件原址、长度及 SHA-256。

## 两平台共用的源码附包

在发行材料中查找 `OpenAL-Soft-1.25.2-LWJGL-b874cc3-sources.tar.gz`，也可从 [LWJGL-CI 下载对应快照](https://codeload.github.com/LWJGL-CI/openal-soft/tar.gz/b874cc37a1ea0c094e7d369d892d37d2cda29239)。核验过的归档大小为 1,409,699 字节，SHA-256 为 `85435a0804ed6c27ef3dcb5064944749087c592641f2296a48997bee66dfa9ac`。

两端库均含版本 `1.1 ALSOFT 1.25.2` 及短提交号 `b874cc3`。对应 [LWJGL-CI 构建提交](https://github.com/LWJGL-CI/openal-soft/commit/b874cc37a1ea0c094e7d369d892d37d2cda29239) 在 [OpenAL Soft 1.25.2 标签](https://github.com/kcat/openal-soft/commit/b2c48f7718ef3fcf67921a8b6534c4914e328970) 之后，含上游修订和 LWJGL 对 CMake、DirectSound、PipeWire 与导出表的改动。两个原生 JAR 内 `META-INF/` 下对应的 `.git` 文件记录其父提交 `7f9c6de1162b1d4604b9a2f8bcd6c53021566221`。这是工作流以 `git log --first-parent --skip 1` 生成的上游标识。编译请选含 LWJGL 改动的 `b874cc37a1ea0c094e7d369d892d37d2cda29239`。

| 平台 | 位于 lib 的 JAR | JAR 中的动态库 | 动态库 SHA-256 |
| --- | --- | --- | --- |
| Windows x64 | `lwjgl-openal-3.4.3-natives-windows.jar` | `windows/x64/org/lwjgl/openal/OpenAL.dll` | `ff0671cba224947ddfd5d338ebc1f8ce502be7aea5cbd599d46cd74473dea0e3` |
| Linux x64 | `lwjgl-openal-3.4.3-natives-linux.jar` | `linux/x64/org/lwjgl/openal/libopenal.so` | `0a8e30eceaf0b69220cb91e6c24d75f57cee7304adac4b77c3430dd454fc7c4f` |

## 构建修改后的库

将附包解压到新的可写目录。进入包含 `CMakeLists.txt` 的源码根目录，按需修改后构建。原工作流和平台参数见包内 `.github/workflows/lwjgl.yml` 及[构建记录](https://github.com/LWJGL-CI/openal-soft/actions/runs/29083981706)。归档含该提交全部 462 份受版本控制的文件，无子模块，含 fmt、GSL、HRTF 及构建脚本。需自备工具链和平台依赖。快照不含 `.git`，因此直接从快照构建时诊断信息中的 Git 分支和提交号会显示为未知。编译器及系统包的补丁版本也可能不同。

**Windows x64** 使用 Visual Studio 2022 的 C++ 工具、Windows SDK 和 CMake，在开发者命令提示符运行[对应配置](https://github.com/LWJGL-CI/openal-soft/blob/b874cc37a1ea0c094e7d369d892d37d2cda29239/.github/workflows/lwjgl.yml#L286-L331)。

```bat
cmake -B build -G "Visual Studio 17 2022" -A x64 -DALSOFT_REQUIRE_WINMM=ON -DALSOFT_REQUIRE_DSOUND=ON -DALSOFT_REQUIRE_WASAPI=ON -DALSOFT_EMBED_HRTF_DATA=ON -DALSOFT_EAX=OFF -DCMAKE_MSVC_RUNTIME_LIBRARY="MultiThreaded$<$<CONFIG:Debug>:Debug>"
cmake --build build --parallel --config Release
```

输出文件为 `build\Release\OpenAL32.dll`，工作流将该文件命名为 `OpenAL.dll`。下方使用绝对路径时可保留构建输出名称。

**Linux x64** 原构建使用 AlmaLinux 8、GCC Toolset 15、CMake、Python 3、binutils，并装有 `alsa-lib-devel pulseaudio-libs-devel portaudio-devel jack-audio-connection-kit-devel dbus-devel pipewire-devel`。[工作流](https://github.com/LWJGL-CI/openal-soft/blob/b874cc37a1ea0c094e7d369d892d37d2cda29239/.github/workflows/lwjgl.yml#L16-L72)中的构建参数如下。最后一步移除调试符号，调试时可以省略。

```bash
source /opt/rh/gcc-toolset-15/enable
cmake -B build \
  -DALSOFT_REQUIRE_RTKIT=ON -DALSOFT_REQUIRE_ALSA=ON -DALSOFT_REQUIRE_OSS=ON \
  -DALSOFT_REQUIRE_PORTAUDIO=ON -DALSOFT_REQUIRE_PULSEAUDIO=ON \
  -DALSOFT_REQUIRE_JACK=ON -DALSOFT_REQUIRE_PIPEWIRE=ON \
  -DALSOFT_EMBED_HRTF_DATA=YES -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_C_FLAGS:STRING="${CMAKE_C_FLAGS} -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0"
cmake --build build --parallel
strip build/libopenal.so
```

## 让游戏使用替换库

退出已运行的游戏，确认替换库与系统架构和 OpenAL 接口兼容。可使用 LWJGL 的 [org.lwjgl.openal.libname 属性](https://github.com/LWJGL/lwjgl3/blob/30fac9b95f99cda97312232be25ba55297bf9951/modules/lwjgl/core/src/main/java/org/lwjgl/system/Configuration.java#L661-L662) 指定动态库[绝对路径](https://github.com/LWJGL/lwjgl3/blob/30fac9b95f99cda97312232be25ba55297bf9951/modules/lwjgl/core/src/main/java/org/lwjgl/system/Library.java#L243-L259)，保留原 JAR 和清单。将下面的示例路径改为可信的本机构建结果，选择无空格的路径。在对应平台发行目录中执行。

**Windows** 新开命令提示符，仅在该窗口为本次启动设置变量。

```bat
set "JDK_JAVA_OPTIONS=-Dorg.lwjgl.openal.libname=C:\audio\build\Release\OpenAL32.dll"
Laevateinn.cmd
```

**Linux** 在 Bash 中执行。

```bash
JDK_JAVA_OPTIONS="-Dorg.lwjgl.openal.libname=$HOME/audio/build/libopenal.so" ./Laevateinn.sh
```

在触发音频初始化后，可用 Windows 进程模块列表或 Linux 的 `/proc/<游戏进程号>/maps` 查看实际加载路径。关闭本次游戏和临时命令窗口，按原方式启动即可恢复默认选择。

### 替换验证范围

Windows x64 已用本目录的源码归档离线编译，源文件未作改动。本次使用 Visual Studio 2026、MSVC 19.52、Windows SDK 10.0.26100 和 CMake 4.3.1，生成器改为 `-G "Visual Studio 18 2026"`，构建用 `--parallel 8`，其余配置与上文相同。

用 Temurin 25.0.5.1+2 和发行包内的 LWJGL 3.4.3 JAR，在三个独立 JVM 中依次验证默认库、绝对路径指定的新编库、清除变量后恢复的默认库。三次实际加载路径和库摘要均符合预期，`alsoft_get_version` 均返回 `1.25.2`。这次验证使用 `ALSOFT_DRIVERS=null`，未启动游戏、打开音频设备或测试音频输出。Linux 的构建和替换步骤尚未实测。
