**English** · [简体中文](README.zh-CN.md) · [Game website](https://cyanpotion.github.io/laevateinn-math-research/en/) · [What’s new](https://cyanpotion.github.io/laevateinn-math-research/en/#notes) · [Illustrated guide](https://cyanpotion.github.io/laevateinn-math-research/en/tour.html)

# Mathematical Days with Dr. Lævateinn

*A free, single-player mathematics research game for Windows and Linux.*

[Download for Windows x64](https://github.com/cyanpotion/laevateinn-math-research/releases/latest/download/Laevateinn-windows-x64.zip) · [Download for Linux x64](https://github.com/cyanpotion/laevateinn-math-research/releases/latest/download/Laevateinn-linux-x64.tar.gz) · [Get it on itch.io](https://xenoamess.itch.io/laevateinn-math-research) · [Release notes and checksums](https://github.com/cyanpotion/laevateinn-math-research/releases/latest)

[![The doctor offers a choice over an unsweetened coffee](docs/store/screenshots/0.2.0/bookmark-en.png)](docs/store/screenshots/0.2.0/bookmark-en.png)

## Can you draw a third leaf?

Draw a path. Each endpoint touches just one edge. Mathematicians call those two endpoints leaves. Bend the path as much as you like and it still has two.

Now draw three edges meeting in the middle. **One more leaf, and there goes the conjecture.** You and Dr. Lævateinn have a new question. Does every finite tree with at least two vertices have *at least* two leaves? Pick a longest path and look at its ends.

[Watch Fifty rows, one idea · 30 seconds](https://cyanpotion.github.io/laevateinn-math-research/en/#trailer) · [Download the English trailer](https://raw.githubusercontent.com/cyanpotion/laevateinn-math-research/master/docs/store/video/seats-30s.en.mp4)

## Start with your own question

Choose from nine topic pools or write a card yourself. Here’s a different puzzle. A theatre has one seat in the first row, two in the second and so on. How many seats are in the first fifty rows? Draw another seating plan upside down and fit the two together.

[![Writing a question in the Idea Pool](docs/store/screenshots/bilingual/en-pool.png)](docs/store/screenshots/bilingual/en-pool.png)

## A letter from the doctor

Dr. Lævateinn asks which part of your proof to check. Open **Inbox** to answer, or pick **Later** while you finish your sketch. Some questions need an answer before she can move on. Others let her keep working. You can discuss a different approach without revising the research brief.

[![Choosing how to test a proof about trees](docs/store/screenshots/0.3.0/inbox-en.png)](docs/store/screenshots/0.3.0/inbox-en.png)

[How replies and drafts work](src/laevateinn-math-research/docs/codex-inbox.md#reading-a-letter) · [0.3.0 release checks](docs/store/release-0.3.0.md) · In-game capture with a scripted question.

## Keep the draft that went wrong

At the research desk, follow the argument from one draft to the next. Put two versions side by side, typeset a PDF or ask the doctor about a passage in a paper. When it’s time for a break, open her green notebook or choose a reply in one of ten short bookmark stories.

| [![Drafting a message for Dr. Lævateinn](docs/store/screenshots/bilingual/en-chat.png)](docs/store/screenshots/bilingual/en-chat.png) | [![Reading a second draft on the bookshelf](docs/store/screenshots/bilingual/en-draft.png)](docs/store/screenshots/bilingual/en-draft.png) |
| --- | --- |
| A question ready to send | A second draft to revisit |

The three research screenshots show the English interface in 0.1.3. The bookmark above is from 0.2.0. [Compare both languages](docs/store/README.md).

- **Talk while she works.** Press Enter to add a message to the current turn. Ctrl+Enter queues it for the next one. Shift+Enter inserts a line break. In chat and paper explanations, Alt+Enter stops the current turn and sends a new message.
- **Save a thought for later.** With history enabled, Ctrl+S saves a plain-text draft in chat or a paper explanation. Check recovered text before sending it. Temporary chats and attachments are excluded.
- **Listen locally.** In More → Voice, change `enabled=false` to `enabled=true` and save. This downloads about 360 MiB from GitHub. Allow 1 GiB of free space. Kokoro reads complete replies on your CPU. English uses the same Chinese voice, zf_044. Names and formulas may sound unusual. Speech is off by default.

## Install and switch languages

Extract the **entire** download into a new writable folder. Quit the game and back up your `.laevateinn` profile, research workspaces and paper library, including its hidden Git history, before upgrading.

| Download | Windows x64 | Linux x64 |
| --- | --- | --- |
| GitHub Releases | `windows/Laevateinn.cmd` | `./linux/Laevateinn.sh` |
| itch.io ZIP | `Laevateinn.cmd` | `./Laevateinn.sh` |

**itch app** · If you installed both the game and *Notes from the Study*, open **Library → Installed** and click **Launch** beside the Windows or Linux game package. The app keeps the PDFs in a separate folder. If an older build asks which Windows script to run, choose `Laevateinn.cmd`.

Linux requires a graphical desktop, Bash, glibc, zlib, PCRE2 8-bit and fonts for Chinese text. Voice setup also needs tar and bzip2. Linux has passed automated checks and still needs hands-on testing. [Report a problem](https://github.com/cyanpotion/laevateinn-math-research/issues).

Select **English** in the top right of the prologue or under **Settings** (F4). Your choice is saved locally. Existing papers, quotations and chat messages keep their original language. Some technical material may still be in Chinese.

## Before you play

- **Offline play.** Write topics, read PDFs, take notes, compare drafts and typeset papers. The package includes Eclipse Temurin JDK 25, Git, pdfLaTeX, fonts and Codex.
- **Online research.** Chat, AI-generated topics and automated research require your own eligible ChatGPT account. Usage limits and charges may apply. Some experiments or formal proofs require additional tools such as Python or Lean.
- **Files and privacy.** Automated research can run local commands, change files and use the network with your permissions. Messages, attachments, papers and tool output may be sent to the provider. Check what you share and verify arguments and references yourself. Journal submissions and public preprints require separate confirmation. [Terms and privacy](src/laevateinn-math-research/packaging/EULA.en.md).

## Build from source

Install Git, Temurin JDK 25, Node.js and Python 3.11 or later. Set `JAVA_HOME` and put its `bin` directory on your path.

```sh
git clone --recurse-submodules https://github.com/cyanpotion/laevateinn-math-research.git
cd laevateinn-math-research
```

On Windows, run `./scripts/build-laevateinn.ps1` in PowerShell, then `./scripts/run-laevateinn.ps1 -SkipBuild`. On Linux, run `bash scripts/run-laevateinn.sh`. Use a separate profile for testing.

[Release history](https://cyanpotion.github.io/laevateinn-math-research/en/#notes) · [Cyan Potion engine](engine/cyan_potion) · [Distribution licenses](src/laevateinn-math-research/docs/distribution-license.md) · [Contributor agreement](CLA.md)

Copyright (C) XenoAmess. The game code is licensed under [AGPL-3.0-only](LICENSE). The engine, artwork and other components have their own terms.
