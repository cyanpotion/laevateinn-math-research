Mathematical Days with Dr. Lævateinn
Version {version}  ·  {platform} x64
English player's guide    |    简体中文请看 README.txt

Read EULA.en.md before using online features. This free package includes Eclipse Temurin JDK {java}, Git, TinyTeX with pdfLaTeX and a separate installation of Codex App Server {codex}. Some experiments need additional tools such as Python or Lean. Model access uses your own eligible ChatGPT plan and can incur charges.

1. Install and launch

Extract the entire archive into a new writable folder. Keep the subfolders together. From the directory containing this guide run {launcher}. Do not launch from inside the compressed archive.

Windows users can double-click Laevateinn.cmd. Run Create-Shortcut.cmd to make a shortcut with the game icon. Run it again if you move the folder. Some Windows paths require a temporary runtime copy. Allow about 1.5 GB of scratch space.

Linux needs a graphical desktop, Bash, glibc, zlib, PCRE2 (8-bit) and fonts with Chinese glyphs. Use a filesystem that permits execution. If your extractor lost the executable bits, run these commands in the game folder.

  chmod +x Laevateinn.sh runtime/git/bin/git runtime/texlive/bin/x86_64-linux/pdflatex
  chmod +x runtime/java/bin/java runtime/java/lib/jspawnhelper
  chmod +x runtime/codex/{codex}/bin/codex runtime/codex/{codex}/bin/codex-code-mode-host runtime/codex/{codex}/bin/codex-exec-server
  chmod +x runtime/codex/{codex}/codex-path/rg runtime/codex/{codex}/codex-resources/bwrap runtime/codex/{codex}/codex-resources/voice/bin/codex-voice-host

Linux has automated coverage and still needs manual testing. Bug reports are welcome.

2. Choose your language and voice

Select English in the top right of the prologue or in Settings (F4). The game remembers your choice locally. Previous conversations and the language of the paper itself remain unchanged. Tell the doctor which language you want for a paper or reply.

Speech is optional. Open More → Voice, change enabled=false to enabled=true and save. On first use the game downloads about 360 MiB from GitHub. Allow 1 GiB of free space. Linux also needs /usr/bin/tar and bzip2. After installation Kokoro runs on your CPU. Adjust volume and speed or disable individual categories. Speech starts after a complete reply arrives. The Chinese voice zf_044 also reads English. Check names and formulas on screen.

3. Try writing offline

Stay signed out to try a manual topic without starting automated research. In the Idea Pool, start a topic card, put the title on the first line and write the question below. Choose to write a paper. The game creates a local Git repository for it. Once signed in, the same action may immediately start automated research.

Open the versions and tools menu at the research desk. Use a quick note to save an English title and text with a PDF preview. For typeset work, edit the manuscript and check the pdfLaTeX result. Open the bookshelf to read drafts or import a PDF. In the reader, use the mouse wheel to scroll, Ctrl+wheel to zoom, and the left and right arrows to turn pages. Switch versions to compare the arguments. Press Esc to return to the conversation.

An exported project, a manuscript snapshot and a sanitized reproduction package serve different purposes. Use the reproduction package for an independent rebuild. Save changes first. Inspect any export before sharing it. Never post the entire workspace as an example.

4. Connect an account

Use Settings to check the bundled Codex installation. The game does not import your personal Codex sign-in. Add an account with a local nickname and complete the provider’s authorization. Select the account, model and reasoning effort. Sending a test question uses your plan. Check usage and budget before starting work.

The network proxy follows the system by default. Pause research and wait for requests to finish before changing it. A manual proxy takes a trusted HTTP host and port without passwords or tokens. New Codex sessions use the change. Browsers have their own settings. The connectivity check reads public sign-in information without running a model.

The game may check for Lean releases at startup. Papers retain their version pins. Literature tracking is off by default. Searches can disclose queries and DOIs to Crossref or OpenCitations. Zotero imports query your local Zotero desktop application. Check the collection and its contents before sharing any materials.

5. Talk, ask questions and follow a paper

In chat, a paper explanation or a research conversation, press Enter to join the current turn, Ctrl+Enter to queue for the next turn or Shift+Enter for a new line. Withdraw the last queued message if needed. In ordinary chat, Alt+Enter stops the turn before sending. Asking for progress does not itself change your research instructions.

With history on, Ctrl+S keeps a plain-text draft in chat or a paper explanation. Save again after editing. Recovered text requires manual review and sending. Attachments and temporary conversations are excluded. Codex may keep separate local sessions.

At the research desk, check the current step and the last progress update. Ask what is taking time or discuss an idea while a tool runs. Compare drafts and inspect the PDF, sources and proof checks. A status message does not certify a proof. Open a separate explanation if you want to read a passage with the doctor.

6. Keep control of automated work

Commands can run with all the permissions of your user account, including outside the paper folder. They can change or delete files and use the network. Use an ordinary system account, keep private materials away and make backups. Prompts, material you attach, manuscripts and command output can be sent to the provider. Do not supply secrets.

The starting directory for each paper is research-workspaces/paper-<id>/ beside the default researches library. Do not edit a working file while a task is writing to it. Pause and check the active task before changing accounts or moving a library. Switching accounts does not change a paper’s research channel. Papers bound to a retired channel can still be read and exported.

Check pending work and account usage when a queue is running. Pausing may leave a local operation finishing. At handover, review the destination account and the material to be sent. Cancel if uncertain. Minimizing or closing to the tray may leave work running. Use the quit action and check for any programs started by research before shutting down or moving files.

7. Publication

Completion puts a paper on your bookshelf. Verify every claim, citation, authorship declaration and the journal’s AI policy yourself. Review the submission files and sign into the journal separately. Only submit once you understand what will be sent.

Zenodo preprints need their own token. Use the dedicated token field in Settings. Check the destination, public files and metadata before confirming. Publishing can make work public permanently. Deleting a local copy does not retract it.

8. Upgrade, move or restore

Quit first. Back up .laevateinn in your home directory, all paper libraries including hidden .git history, research-workspaces and paper_lessons_learned. Keep backups private. Account credentials may be tied to your system. Cloud saves do not back up papers.

Extract to a clean writable folder and keep your previous installation. Copy your workspaces and research notes into the corresponding locations before the first launch. Reselect any external library. Check paper identities, editions, proxy and proof tools before signing in. Keep the original folders until verified. To roll back, preserve new work separately and restore the complete earlier backup. Older versions may not read newer chat recovery records.

9. Verify files and report a problem

Compare the downloaded archive with ARCHIVES.sha256 on the GitHub release. SHA256SUMS inside your installation lists the distributed files. If an executable is missing, restore the complete package from the official release. Leave runtime versions and source inventories together. For a blank window or missing sound, check graphics drivers, available fonts, the selected audio device and the game volume.

The game code is AGPL-3.0-only. See LICENSE, EULA.en.md, licenses/runtime/tool-sources.md and the source archives at https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v{version}.
Report problems at https://github.com/cyanpotion/laevateinn-math-research/issues with the version, system and sanitized steps. Never include login details, complete logs or private research.
