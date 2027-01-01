# GitHub 与 Steam 发行许可

2026 年 12 月 30 日，本仓库五款游戏的自有代码统一采用 [GNU Affero General Public License 第 3 版](../../../LICENSE)，标识为 [AGPL-3.0-only](https://spdx.org/licenses/AGPL-3.0-only.html)。游戏计划在 Steam 免费提供。当前只提供这项游戏许可，没有单独的商业协议。旧的[非商业草案](noncommercial-draft.md)及其 [Steam 条款](steam-eula-draft.md)均未采用。[早期比较](license-comparison.md)只供查阅。

0.1.2 起使用[随包许可及隐私说明](../packaging/EULA.md)，涵盖在线服务、本机命令、存档与退出授权。游戏不收取下载费，不销售模型额度。

## 使用与分发

- 允许商业使用和收费分发。分发时应遵守许可，保留版权、许可及免责说明。修改后分发须注明改动和日期。发布二进制时，按第 6 条提供对应源码。计划在每个下载入口旁提供同版本源码和构建说明，下载源码不另收费。
- 按第 13 条，修改程序后，若修改版支持通过网络远程交互，须向所有这样交互的用户显著提供免费取得该版对应源码的机会。玩家在本机使用游戏调用在线服务，不会因此负有公开自己论文的义务。按第 2 条，输出本身构成受许可约束的作品时另论。
- 旧版已授予的权利继续按原条款有效。贡献者对项目的[授权](../../../CLA.md)单独管理。将来如需另行授权，先核实涉及作品的权利范围。

## 发行核对

| 对象 | 要核对的内容 |
|---|---|
| 游戏 | [模块 POM](../pom.xml)声明 AGPL-3.0-only。两平台发行目录的 `LICENSE` 和游戏 JAR 的 `META-INF/LICENSE` 使用同一份 [GNU 官方英文全文](https://www.gnu.org/licenses/agpl-3.0.txt)。JAR 内的 [NOTICE](../src/main/resources/META-INF/NOTICE)写明版权及仅适用第 3 版。按[源码附包说明](../packaging/game-sources.md)核对发行提交、构建脚本和实际可下载文件。|
| 独立组件 | Cyan Potion 引擎采用 MIT，[原版 Codex 0.180.0](https://github.com/openai/codex/blob/rust-v0.180.0/LICENSE)采用 Apache 2.0。保留独立组件、运行库、字体和其他第三方文件的原许可与必要声明。按[源码材料清单](../packaging/SOURCE-MATERIALS.md)核验 Temurin、语音库、Linux bwrap 和 OpenAL Soft 等材料。|
| 素材 | 逐项核对[画面、图标和声音来源](asset-provenance.md)。游戏许可不改变第三方作品的权属。|
| GitHub 与 Steam | 上线前实测公开下载权限、同版源码入口及分发条款，核对 Steam 实际签署的分发协议。仓库提交不代表已对外发布。|
| 在线服务 | 申请时描述了付费分发。按当前免费发行计划与[官方接入说明](https://developers.openai.com/siwc/quickstart)核实订阅接入资格。游戏免费不代表模型或出版服务免费。|
