# GitHub 与 Steam 的免费发行方案

2026 年 12 月 30 日决定，Steam 免费提供本游戏，GitHub 计划公开源码。对有权重新授权的新版本，游戏代码也不许用于商业项目。[非商业源码许可草案](noncommercial-draft.md)和 [Steam 条款草案](steam-eula-draft.md)均待复核，本页不更改现有授权。

比较现成许可与草案的优劣，见[游戏源码许可怎么选](license-comparison.md)。

## 为什么要换许可

[GPLv3 第 2、4、7、10 条](https://opensource.org/license/gpl-3.0)允许符合条件的用户运行、复制和收费分发，允许移除这类额外限制。给同一套代码同时提供 GPL 和可选的禁商用许可，仍可选择 GPL。换一份下载协议也无法使全体后续接收者失去已有许可。已依法取得旧版且遵守条件的用户可以继续维护、商用和分发旧版，权利也覆盖他们可以从旧版取得的相同代码。禁商用不能追溯消除这条路径。

[开源定义第 6 条](https://opensource.org/osd)要求不得排除商业用途。新版对外称「源码公开，限非商业使用」。标准 [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0)为教育机构和公共研究组织等提供了不问资助来源及相应义务的许可。项目希望按实际用途限制商业项目，因此另拟条款，未使用 PolyForm 名称或标识。草案允许非商业修改和再分发，保留修改版交付源码的要求。

## 现有权利与发行前检查

| 对象 | 核实结果与行动 |
|---|---|
| 本游戏 | 截至 `c9b02079d`，[模块 POM](../pom.xml) 与[仓库许可](../../../LICENSE)为 GPL-3.0-or-later。GitHub 当前仓库为私有。目录提交记录仅见 XenoAmess 这一作者名，不能据此确认代码来源或对外授权情况。逐项核实引入代码、委托制作、[贡献授权](../../../CLA.md)生效范围和[画面声音来源](asset-provenance.md)。未取得改授权的部分应按原许可处理，必要时移除或替换。|
| 首次公开 | 核实旧版实际交付范围。若要避免新用户直接取得历史 GPL 版，采用经核权的新发行快照和独立的公开仓库，避免直接公开旧提交和标签。保留原历史，继续履行已交付版本的义务。GitHub 公开库仍受[平台条款 D.5](https://docs.github.com/en/site-policy/github-terms/github-terms-of-service)的查看和派生复制授权约束。|
| 游戏发布文件 | 首个适用版本须指定许可人、版本、提交及授权清单。同步更新发行仓库说明、游戏模块 POM、JAR 内的 `META-INF/LICENSE`、两平台 `LICENSE`、发行说明、打包和验证脚本、Steam 页面及随附 EULA。验收时从下载包核对一致性。其他游戏和共享引擎维持原授权。|
| 引擎和外部组件 | 引擎采用 MIT。[原版 Codex 0.180.0](https://github.com/openai/codex/blob/rust-v0.180.0/LICENSE)采用 [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0)。保留各自的许可和必要声明。游戏条款不覆盖这些独立组件。逐件复核 Java 依赖、字体、原生库、Windows 运行库等的许可和组合方式。按[源码材料清单](../packaging/SOURCE-MATERIALS.md)实际提供 Temurin、语音库、Linux bwrap 及 OpenAL Soft 等对应材料，验证下载与替换途径。文件哈希仅验证文件一致性。|
| ChatGPT 方案 | [官方说明](https://developers.openai.com/siwc/token-sharing-open-source)讨论开源和本地运行的应用，[快速入门](https://developers.openai.com/siwc/quickstart)同时区分开源伙伴和特定私有客户端。免费、公开源码和严格开源是不同条件。现有[接入记录](client.md)中的申请描述了付费方案。按新方案核实免费、公开源码但限制商用的本地第三方游戏能否通过当前授权方式使用用户订阅。仅改变推理通道不会改变游戏所用的授权流程。|
| Steam | 将同版游戏许可全文和适用范围提供给玩家。分开核实平台的分发授权、[Steam 用户协议](https://store.steampowered.com/subscriber_agreement/)与开发者实际签订的分发协议。游戏免费不代表模型、投稿或出版服务免费。|

## 需要确认的边界

草案按项目用途判断。个人学习、无商业目的的研究和投稿可以使用。把代码放入收费游戏、企业内部商业产品研发或有偿代写服务需要另行授权。草案不要求用户把论文或研究数据按游戏许可发布。独立成果后来用于商业出版与一开始就承接收费委托是两件事。

正式采用前，由权利人确认项目边界、修改版源码义务、版权主体及适用法。由熟悉发行地区和平台协议的律师复核可执行性。当前未替换任何有效许可证、公开仓库或对外提交条款。
