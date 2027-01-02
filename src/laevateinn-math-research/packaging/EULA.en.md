# Mathematical Days with Dr. Lævateinn — End-user licence and privacy notice

2 January 2027 · Desktop version 0.2.1 · [简体中文](EULA.md)

## Optional local speech

When you enable speech for the first time, the game downloads sherpa-onnx and the Kokoro voice pack from GitHub. The file host receives the network information needed for the download. Speech synthesis processes text on your computer and does not upload conversations to a speech service. Questions and research still use your configured AI service. The voice pack lives under `voice` in your profile and is separate from the game download.

## Licence and your work

The game is free. The game program is licensed under the [GNU Affero General Public License version 3](LICENSE) (AGPL-3.0-only). You may run, study, modify and redistribute it under that licence. This notice does not limit those rights. The engine and independent components have their own licences. See the licenses directory, [tool sources](licenses/runtime/tool-sources.md) and [corresponding source downloads](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.2.1).

The game uses generative tools for art, music, text and programming assistance. Using the game does not transfer your rights in your input or papers to the developer. Check that you have permission to use your materials, respect authorship and confidentiality, and review your intended journal’s AI policy.

## Before using local tools and online services

You can choose a topic manually, take notes, compare versions, typeset and read offline. Chat, online topic generation and automated research require you to authorize your own ChatGPT plan with OpenAI. Your agreement with the provider governs account limits, usage and any charges. Once signed in, choosing to write a paper may immediately start research if startup checks pass. Queued work, retries and background tasks may continue to use your allowance. Check the task status and quit the game to stop. Minimizing or closing to the tray keeps the process running.

**Automated research can run commands with your operating system account’s permissions.** The paper directory is the starting location. Commands can access other files, change or delete data, launch programs and connect to the network. Untrusted websites, attachments and model errors can influence them. Use an ordinary user account, back up data and move sensitive materials out of reach first. Do not supply secrets, manuscripts you lack permission to share or personal information.

Models can make mistakes, repeat others’ work or invent citations. Independently verify arguments, code, sources and tool results. Completed research is archived on your local bookshelf. Public preprints require separate confirmation. You decide whether to submit to a journal. To the extent permitted by law, the program is provided as is. The developer does not guarantee correct research, freedom from data loss, continued availability of external services or acceptance for publication. See sections 15 and 16 of the AGPL for the disclaimer of warranty and limitation of liability. Rights and liabilities that cannot lawfully be excluded or limited are unaffected.

## Privacy, saves and deletion

- Your computer stores preferences, achievements, story progress, remembered account authorizations and some conversations. Some records use plain text. The default profile is `.laevateinn` in your home directory. The paper library defaults to `researches` in the game folder or the location you choose, including hidden Git history. `research-workspaces` may contain copies of papers, command results and logs. `paper_lessons_learned` may hold research notes. Include hidden files in backups and keep them private.
- With history enabled for chat and paper explanations, the game can save text drafts you keep with Ctrl+S and pending or queued text for recovery. You must resend recovered text yourself. Temporary conversations stay out of the game’s chat history. Codex separately stores sessions locally.
- Once you authorize online features, Codex sends prompts, relevant conversations, topics, manuscripts, selected attachments or pages and tool output to OpenAI to answer questions and perform tasks. Online searches, downloads, update checks and external commands may also send requests and network information to the sites involved. Publishing a preprint sends the material you confirm to the selected service. For third-party processing, retention, international transfers and deletion, see the relevant provider’s policies, including [OpenAI](https://openai.com/policies/privacy-policy/) and [Zenodo](https://about.zenodo.org/privacy-policy/).
- Standalone and itch.io builds use local saves. Only when Steam Cloud is configured and enabled does the Steam client synchronize story progress, achievements, bookshelf progress and interface settings from the dedicated Steam profile. Papers, accounts, conversations and command history are excluded. Back up your papers separately.
- Sign out in account management to attempt to revoke authorization and check its status with the provider. After quitting, you can back up, export or delete your local profile, library and workspaces. Uninstalling may leave records behind. Deleting local copies does not retract sent or published data. Contact the respective platform about cloud copies.
- The [issue tracker](https://github.com/cyanpotion/laevateinn-math-research/issues) is public. Share only a sanitized version number, operating system and steps to reproduce. Keep sign-in details, private papers and complete logs out of reports.
